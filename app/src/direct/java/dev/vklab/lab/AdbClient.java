package dev.vklab.lab;

import android.os.Build;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Date;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import io.github.muntashirakon.adb.AdbConnection;
import io.github.muntashirakon.adb.AdbStream;
import io.github.muntashirakon.adb.PairingConnectionCtx;

/** One ephemeral pairing, one TLS connection, one private display. No reusable command API. */
public final class AdbClient {
    private static final ThreadLocal<AdbClient> OWNER = new ThreadLocal<>();
    private final AtomicReference<Socket> active = new AtomicReference<>();
    private volatile boolean closed;
    private volatile AdbConnection connection;
    private int expectedPort;
    private boolean paired, ready;
    private int launchDisplay=-1;
    private boolean launchAttempted;
    private volatile java.util.function.BooleanSupplier permission;
    private final AdbPolicy policy;
    private AdbPolicy.Window initial;

    AdbClient(AdbPolicy policy){this.policy=policy;}

    // Called synchronously by the two socket creation sites in the pinned upstream client.
    public static Socket dial(String host, int port) throws IOException {
        AdbClient owner = OWNER.get();
        if (owner == null || !AdbPolicy.LOOPBACK.equals(host) || !AdbPolicy.validPort(port)
                || owner.expectedPort != port || owner.closed) throw new InterruptedIOException();
        owner.expectedPort = -1;
        Socket s = new Socket(Proxy.NO_PROXY);
        if (!owner.active.compareAndSet(null,s)) {
            s.close();
            throw new IOException();
        }
        try {
            owner.check();
            s.connect(new InetSocketAddress(AdbPolicy.LOOPBACK, port), 3000);
            if (!s.getInetAddress().isLoopbackAddress() || !s.getLocalAddress().isLoopbackAddress()) {
                throw new IOException();
            }
            s.setSoTimeout(owner.paired ? AdbPolicy.READY_MS + 10000 : 10000);
            owner.check();
            return s;
        } catch (IOException | RuntimeException failure) {
            s.close();
            throw failure;
        }
    }

    void restrict(java.util.function.BooleanSupplier permission) {
        this.permission=java.util.Objects.requireNonNull(permission);
    }

    void check() throws IOException {
        // Binder queries can block. Cancellation must never wait for a system permission query.
        java.util.function.BooleanSupplier guard=permission;
        if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        if (guard!=null && (!guard.getAsBoolean() || closed)) throw new InterruptedIOException();
    }

    // Uses only an in-memory JCA key. Nothing is written to preferences, files or AndroidKeyStore.
    private static Certificate certificate(KeyPair key) throws Exception {
        long now = System.currentTimeMillis();
        X500Name name = new X500Name("CN=" + AdbPolicy.LABEL);
        byte[] der = new JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now),
                new Date(now - 60000), new Date(now + 3600000), name, key.getPublic())
                .build(new JcaContentSignerBuilder("SHA256withRSA").build(key.getPrivate()))
                .getEncoded();
        return CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
    }

    void verify(int pairing, int connect, byte[] code) throws Exception {
        try {
            if (paired || pairing == connect || !AdbPolicy.validPort(pairing) || !AdbPolicy.validPort(connect)
                    || code.length != 6) throw new IllegalArgumentException();
            for (byte b : code) if (b<'0' || b>'9') throw new IllegalArgumentException();
            check();
            OWNER.set(this);
            KeyPairGenerator keys = KeyPairGenerator.getInstance("RSA");
            keys.initialize(2048);
            KeyPair key = keys.generateKeyPair();
            Certificate cert = certificate(key);
            check();
            expectedPort = pairing;
            try (PairingConnectionCtx ctx = new PairingConnectionCtx(AdbPolicy.LOOPBACK, pairing,
                    code, key.getPrivate(), cert, AdbPolicy.LABEL)) {
                ctx.start();
            } finally {
                Arrays.fill(code, (byte)0);
                closeSocket();
            }
            paired = true;
            check();
            expectedPort = connect;
            AdbConnection adb = AdbConnection.create(AdbPolicy.LOOPBACK, connect, key.getPrivate(),
                    cert, Build.VERSION.SDK_INT);
            connection = adb;
            check();
            if (!adb.connect(7, TimeUnit.SECONDS, true)) throw new SocketTimeoutException();
            check();
            // Only the first line is relevant. No device inventory or raw output is kept.
            try (AdbStream stream = adb.open(AdbPolicy.STATE)) {
                byte[] line = new byte[12];
                int len = 0;
                while (len < line.length) {
                    int count = stream.read(line,len,line.length-len);
                    if (count <= 0) break;
                    len += count;
                    if (line[len-1] == '\n') break;
                }
                if (len >= line.length || !AdbPolicy.sameSdk(new String(line,0,len,
                        StandardCharsets.US_ASCII), Build.VERSION.SDK_INT)) throw new AdbPolicy.WrongSdk();
            }
            check();
            ready = true;
        } catch (io.github.muntashirakon.adb.AdbPairingRequiredException |
                 io.github.muntashirakon.adb.AdbAuthenticationFailedException denied) {
            throw new AdbPolicy.AuthFailure();
        } finally {
            OWNER.remove();
            Arrays.fill(code,(byte)0);
        }
    }

    boolean alive() {
        AdbConnection adb=connection;
        return !closed && adb!=null && adb.isConnectionEstablished();
    }

    static final class LaunchDenied extends IOException {}
    static final class FocusDenied extends IOException {}

    void launch(int id) throws Exception {
        check();
        if (!ready || !alive() || launchAttempted || id<=0 || permission==null) throw new IOException();
        launchAttempted=true;
        byte[] reply=receipt(connection.open(policy.launch(id)));
        try {
            if (!policy.launched(reply)) throw new LaunchDenied();
            launchDisplay=id;
        } finally { Arrays.fill(reply,(byte)0); }
    }

    private byte[] receipt(AdbStream opened) throws Exception {
        int limit=2048;
        byte[] result=new byte[limit+1];
        int count=0;
        try (AdbStream stream=opened) {
            while (count<result.length) {
                check();
                int n;
                try { n=stream.read(result,count,result.length-count); }
                catch (IOException closedStream) {
                    if (!stream.isClosed()) throw closedStream;
                    break;
                }
                if (n<=0) break;
                count+=n;
            }
            if (count>limit) throw new LaunchDenied();
            check();
            if (!alive()) throw new IOException();
            return Arrays.copyOf(result,count);
        } finally {
            Arrays.fill(result,(byte)0);
        }
    }

    private AdbPolicy.Window window(int id) throws Exception {
        check();
        byte[] reply=receipt(connection.open(policy.window()));
        try { return AdbPolicy.Window.parse(reply,id,policy); }
        finally { Arrays.fill(reply,(byte)0); }
    }

    AdbPolicy.Window verifyWindow(int id) throws Exception {
        if(id<=0 || id!=launchDisplay || !ready || !alive())throw new FocusDenied();
        AdbPolicy.Window current=window(id);
        if(current==null || initial!=null && !initial.same(current))throw new FocusDenied();
        initial=current;
        return current;
    }

    interface Check { void run() throws Exception; }

    void send(int id,DeviceControlBackend.Input action,Check verifyPixels) throws Exception {
        String command=AdbPolicy.command(id,action);
        if(!verifyWindow(id).focused){
            // Never synthesize focus for keyboard events. A user-approved cancelled contact
            // may still affect a program on DOWN. Require an unchanged scene afterwards.
            if(action instanceof DeviceControlBackend.Text)throw new FocusDenied();
            verifyPixels.run();
            check();
            silent(connection.open(AdbPolicy.focusGesture(id,false)));
            check();
            silent(connection.open(AdbPolicy.focusGesture(id,true)));
            for(int i=0;i<4;i++){
                Thread.sleep(100);
                if(verifyWindow(id).focused)break;
            }
        }
        verifyPixels.run();
        if(!verifyWindow(id).focused)throw new FocusDenied();
        check();
        silent(connection.open(command));
    }

    private void silent(AdbStream opened) throws Exception {
        try (AdbStream stream = opened) {
            // input is silent on success. The library signals EOF by closure or -1.
            int read;
            try {
                read=stream.read(new byte[1],0,1);
            } catch (IOException eof) {
                if (!stream.isClosed()) throw eof;
                read=-1;
            }
            if (read != -1 || !connection.isConnectionEstablished()) throw new IOException();
        }
        check();
    }

    private void closeSocket() {
        Socket s = active.getAndSet(null);
        if (s != null) try { s.close(); } catch (IOException ignored) {}
    }

    // Invalidate the session synchronously. Waiting for a reader thread stays off the UI thread.
    void cancel() {
        closed = true;
        closeSocket();
    }

    void dispose() {
        cancel();
        permission=null;
        AdbConnection adb = connection;
        connection = null;
        if (adb != null) try { adb.close(); } catch (IOException ignored) {}
    }
}
