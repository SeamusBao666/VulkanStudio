package dev.vklab.lab;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * A bound-only dependency while a foreground-initiated editor task is active.
 * Android caches the service Binder. Only return fresh, one-task endpoints from it.
 * No commands, credentials or "stopped" assertion are accepted by this factory.
 */
public final class RuntimeLease extends Service {
    @Override public IBinder onBind(Intent intent){
        return new Binder(){
            @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags)throws RemoteException{
                if(code!=RuntimeWire.OPEN)return super.onTransact(code,data,reply,flags);
                RuntimeEndpoint.authorize(getApplicationContext(),data);
                data.enforceNoDataAvail();
                if(reply==null||(flags&IBinder.FLAG_ONEWAY)!=0)return false;
                var endpoint=new RuntimeEndpoint(getApplicationContext(),false);
                reply.writeNoException();
                reply.writeInt(android.os.Process.myUid());
                reply.writeStrongBinder(endpoint);
                return true;
            }
        };
    }
}
