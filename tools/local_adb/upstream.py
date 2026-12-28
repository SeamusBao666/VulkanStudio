"""Build-only restrictions on LibADB Android 3.1.1. No replacement protocol or crypto."""
from pathlib import Path
import zipfile


def adapt(name, s):
    def replace(before, after):
        nonlocal s
        if s.count(before) != 1:
            raise ValueError(f"Unrecognised {name} source: {before[:40]}")
        s = s.replace(before, after)

    def span(begin, end, after):
        nonlocal s
        a = s.index(begin)
        b = s.index(end, a+len(begin))
        s = s[:a] + after + s[b:]

    if name == "AdbConnection.java":
        replace("new Socket(host, port)", "dev.vklab.lab.AdbClient.dial(host, port)")
        replace("switch (msg.command) {", """
                    if (!mIsTls && msg.command != AdbProtocol.A_STLS
                            || mIsTls && msg.command == AdbProtocol.A_STLS) {
                        throw new IOException("Expected wireless ADB with TLS");
                    }
                    switch (msg.command) {""")
        span("case AdbProtocol.A_AUTH:", "case AdbProtocol.A_CNXN:",
             'case AdbProtocol.A_AUTH: throw new IOException("Legacy AUTH disabled");\n                        ')
        replace("mMaxData = msg.arg1;", """if (mConnectionEstablished || msg.arg1 < 4096
                                        || msg.arg1 > AdbProtocol.getMaxData(mApi)) throw new IOException();
                                mMaxData = msg.arg1;""")
        # No service registry / mutable generic service builder in Studio.
        span("    /**\n     * Opens an {", "    /**\n     * Opens an AdbStream", "")
        replace("e.printStackTrace();", "")
        # Retain the cause for local allowlisted error classification. Never render its message.
        replace('throw new IOException("Connection failed");',
                'throw new IOException("Connection failed", connectionException);')
        # Avoid missing a loopback reply between sending OPEN and waiting for OKAY.
        span("// Send OPEN", "// Check if the OPEN", """synchronized (stream) {
            sendPacket(AdbProtocol.generateOpen(localId, Objects.requireNonNull(destination)));
            while (!stream.openAck() && !stream.isClosed()) stream.wait();
        }

        """)
        # A silent input tap can close between OKAY and the caller's first read.
        replace("if (stream.isClosed()) {", "if (stream.isClosed() && !stream.openAck()) {")
    elif name == "AdbStream.java":
        replace("    public boolean isClosed() {", """    boolean openAck() { return mRemoteId != 0; }

    public boolean isClosed() {""")
        # The original reader could sleep after the peer had queued its final payload.
        replace("while ((data = mReadQueue.poll()) == null && !mIsClosed)",
                "while ((data = mReadQueue.poll()) == null && !mIsClosed && !mPendingClose)")
    elif name == "PairingConnectionCtx.java":
        span("        Socket socket;", "        socket.setTcpNoDelay",
             "        Socket socket = dev.vklab.lab.AdbClient.dial(mHost, mPort);\n")
        # Only bundled public Conscrypt. No framework reflection, hidden APIs or fallback.
        span('    @SuppressLint("PrivateApi")', "    private void writeHeader", """
    private byte[] exportKeyingMaterial(SSLSocket socket, int length) throws SSLException {
        return org.conscrypt.Conscrypt.exportKeyingMaterial(socket, EXPORTED_KEY_LABEL, null, length);
    }

""")
        replace("Log.d(TAG, theirPeerInfo.toString());", "")
        replace("mInputStream.close();", "if (mInputStream != null) mInputStream.close();")
        replace("mOutputStream.close();", "if (mOutputStream != null) mOutputStream.close();")
        replace("if (mState != State.Ready) {\n            mPairingAuthCtx.destroy();",
                "if (mPairingAuthCtx != null) {\n            mPairingAuthCtx.destroy();")
    elif name == "SslUtils.java":
        # Do not retain an earlier pairing key in the upstream static SSLContext cache.
        span("    private static boolean customConscrypt", "        sslContext.init(", """
    @NonNull
    public static SSLContext getSslContext(KeyPair keyPair) throws NoSuchAlgorithmException, KeyManagementException {
        SSLContext sslContext = SSLContext.getInstance("TLSv1.3", org.conscrypt.Conscrypt.newProvider());
""")
    else:
        return s
    return "// Modified for the Studio local ADB backend. See upstream.py.\n" + s


def prepare(source, dest):
    dest.mkdir(exist_ok=True)
    with zipfile.ZipFile(source) as z:
        for path in z.namelist():
            name = Path(path).name
            if not path.endswith(".java") or "/android/" in path or name in {
                    "AbsAdbConnectionManager.java", "LocalServices.java", "PRNGFixes.java"}:
                continue
            s = adapt(name, z.read(path).decode())
            (dest / name).write_text(s,encoding="utf-8")
