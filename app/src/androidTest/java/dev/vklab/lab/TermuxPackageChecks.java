package dev.vklab.lab;

import java.util.List;
import static dev.vklab.lab.TermuxPackage.*;

/** Synthetic snapshots only. No package installation, shell or account is needed. */
final class TermuxPackageChecks {
    private TermuxPackageChecks(){}
    private static final String F="228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42";
    private static final String G="b6da01480eefd5fbf2cd3771b8d1021ec791304bdd6c4bf41d3faabad48ee5e1";
    private static final String P="738f0a30a04d3c8a1be304af18d0779bcf3ea88fb60808f657a3521861c2ebf9";
    private static Installed app(String cert){
        return new Installed(cert,"0.119.0-beta.3",101,true,false,true);
    }
    private static Status expect(State expected,Installed main,String... shared){
        var status=classify(true,main,List.of(shared));
        if(status.state()!=expected)throw new AssertionError(expected+" got "+status.state());
        return status;
    }
    static void run(){
        if(classify(false,app(F),List.of()).state()!=State.UNSUPPORTED)throw new AssertionError("wrong ABI");
        expect(State.MISSING,null);
        expect(State.MISSING,null,F);
        expect(State.CONFLICT,null,G);
        expect(State.CONFLICT,app(F),F,G);
        expect(State.CONFLICT,app(F),"");
        expect(State.GITHUB,app(G),G);
        expect(State.PLAY,app(P));
        expect(State.UNVERIFIED,app("a".repeat(64)));
        expect(State.UNVERIFIED,app(""));
        expect(State.DISABLED,new Installed(F,"1",1,false,false,true));
        expect(State.DISABLED,new Installed(F,"1",1,true,true,true));
        expect(State.DISABLED,new Installed(F,"1",1,true,false,false));
        for(var state:State.values()){
            var sameVersion=new Status(state,"0.118.3",101);
            if(directVersion(sameVersion)!=(state==State.READY))throw new AssertionError("direct version "+state);
        }
        var supported=expect(State.READY,new Installed(F,"0.118.3",101,true,false,true));
        if(!describe(supported).contains("0.118.3")||!describe(supported).contains("F-Droid")||
            !describe(expect(State.MISSING,null)).contains("Termux"))throw new AssertionError("Termux origin or diagnosis");
        var first=expect(State.READY,app(F),F,F);
        if(directVersion(first)||!describe(first).contains(first.version()))throw new AssertionError("unverified direct version");
        if(!first.equals(expect(State.READY,app(F)))||first.updated()!=101||!"0.119.0-beta.3".equals(first.version()))
            throw new AssertionError("unstable snapshot");
        if(first.equals(expect(State.READY,new Installed(F,first.version(),102,true,false,true)))||
            first.equals(expect(State.READY,new Installed(F,"0.120",101,true,false,true)))||
            first.equals(expect(State.MISSING,null)))throw new AssertionError("stale installation");
        if(!expect(State.UNVERIFIED,new Installed(G+"0","x\ntrusted",1,true,false,true)).version().isEmpty())
            throw new AssertionError("unsafe display");
        try{
            byte[] sample={97,98,99};
            if(!digest().isEmpty()||!digest(sample,sample).isEmpty()||!digest(new byte[0]).isEmpty()||
                !digest(sample).equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))
                throw new AssertionError("single signer");
        }catch(java.security.NoSuchAlgorithmException failure){throw new AssertionError(failure);}
    }
}
