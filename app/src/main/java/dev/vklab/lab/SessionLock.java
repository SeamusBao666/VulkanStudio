package dev.vklab.lab;

import android.app.Activity;
import android.app.KeyguardManager;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.function.Consumer;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Optional cold-start unlock. One system-authenticated Keystore operation wraps or
 * unwraps a random session key. Only the host process retains that key across refreshes. */
final class SessionLock {
    private static final String ALIAS="dev.vklab.lab.siwc.lock.v2";
    private static final int AUTH=BiometricManager.Authenticators.BIOMETRIC_STRONG|
        BiometricManager.Authenticators.DEVICE_CREDENTIAL;
    private static final int WRAPPED=12+32+16;
    private static final String GCM="AES/GCM/NoPadding";
    private final byte[] wrapped;
    private final SecretKey session;

    private SessionLock(byte[] wrapped,byte[] raw){
        this.wrapped=wrapped;
        session=new SecretKeySpec(raw,"AES");
    }
    private static KeyStore store()throws Exception{
        var ks=KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        return ks;
    }
    static void forget(){
        try{store().deleteEntry(ALIAS);}catch(Exception ignored){}
    }
    private static Cipher operation(byte[] record)throws Exception{
        Cipher op=Cipher.getInstance(GCM);
        if(record==null){
            var keys=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            keys.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0,KeyProperties.AUTH_BIOMETRIC_STRONG|KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .build());
            op.init(Cipher.ENCRYPT_MODE,keys.generateKey());
        }else{
            if(record.length<2+WRAPPED+28||record[0]!=2)throw new IOException();
            op.init(Cipher.DECRYPT_MODE,store().getKey(ALIAS,null),new GCMParameterSpec(128,record,2,12));
        }
        return op;
    }

    static void authenticate(Activity a,byte[] record,CancellationSignal cancel,Consumer<SessionLock> done){
        try{
            if(!a.getSystemService(KeyguardManager.class).isDeviceSecure()||
                a.getSystemService(BiometricManager.class).canAuthenticate(AUTH)!=BiometricManager.BIOMETRIC_SUCCESS){
                done.accept(null);return;
            }
            Cipher op=operation(record);
            var prompt=new BiometricPrompt.Builder(a).setAllowedAuthenticators(AUTH)
                .setTitle(record==null?"保持 ChatGPT 登录":"解锁 ChatGPT")
                .setSubtitle("Vulkan Studio · 只在本机验证").build();
            prompt.authenticate(new BiometricPrompt.CryptoObject(op),cancel,a.getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback(){
                    @Override public void onAuthenticationError(int code,CharSequence message){done.accept(null);}
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result){
                        SessionLock lock=null;
                        try{
                            if(!cancel.isCanceled()&&result.getCryptoObject().getCipher()==op)lock=finish(op,record);
                        }catch(Exception ignored){}
                        done.accept(lock);
                    }
                });
        }catch(Exception unavailable){done.accept(null);}
    }

    private static SessionLock finish(Cipher op,byte[] record)throws Exception{
        byte[] raw=new byte[32];
        try{
            byte[] sealed;
            if(record==null){
                new SecureRandom().nextBytes(raw);
                byte[] iv=op.getIV(),encrypted=op.doFinal(raw);
                if(iv.length!=12||encrypted.length!=48)throw new IOException();
                sealed=Arrays.copyOf(iv,WRAPPED);
                System.arraycopy(encrypted,0,sealed,12,48);
            }else{
                raw=op.doFinal(record,14,48);
                if(raw.length!=32)throw new IOException();
                sealed=Arrays.copyOfRange(record,2,2+WRAPPED);
            }
            return new SessionLock(sealed,raw);
        }finally{Arrays.fill(raw,(byte)0);}
    }

    byte[] header(int bits){
        byte[] header=new byte[2+WRAPPED];
        header[0]=2;
        header[1]=(byte)bits;
        System.arraycopy(wrapped,0,header,2,WRAPPED);
        return header;
    }
    SecretKey key(){return session;}

    byte[] open(byte[] record)throws Exception{
        int offset=2+WRAPPED;
        var cipher=Cipher.getInstance(GCM);
        cipher.init(Cipher.DECRYPT_MODE,session,new GCMParameterSpec(128,record,offset,12));
        cipher.updateAAD(record,0,offset);
        return cipher.doFinal(record,offset+12,record.length-offset-12);
    }
}
