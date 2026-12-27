package dev.vklab.lab;

import java.util.List;

/** Chosen locally. Never exposed as a Studio operation or included in an invitation. */
enum Approval {
    MANUAL("手动审批"), AUTO("自动审批");
    final String title;
    Approval(String title){this.title=title;}

    // In memory only. The account is a profile identifier, never a credential.
    // A reload starts a fresh workspace even if its name and content are unchanged.
    record Scope(Object workspace,String project,String account,long session,boolean history,
                 boolean image,List<String> attached,List<String> automatic){
        Scope{
            attached=List.copyOf(attached);
            automatic=List.copyOf(automatic);
        }
        @Override public String toString(){return "Agent disclosure scope";}
    }

    boolean direct(Scope grant,Scope request,boolean review){
        return this==AUTO&&!review&&grant!=null&&request!=null&&request.session>=0&&
            grant.workspace==request.workspace&&grant.project.equals(request.project)&&
            grant.account.equals(request.account)&&grant.session==request.session&&
            (!request.history||grant.history)&&(!request.image||grant.image)&&
            grant.attached.containsAll(request.attached)&&grant.automatic.containsAll(request.automatic);
    }
}
