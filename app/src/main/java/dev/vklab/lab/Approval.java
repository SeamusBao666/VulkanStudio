package dev.vklab.lab;

import java.util.List;

/** Chosen locally. Never exposed as a Studio operation or included in an invitation. */
enum Approval {
    MANUAL("手动审批"), AUTO("自动审批");
    final String title;
    Approval(String title){this.title=title;}

    // Missing means first use. Never treat an unknown stored choice as automatic.
    static Approval preference(Object saved){
        return saved==null||AUTO.name().equals(saved)?AUTO:MANUAL;
    }

    // Disclosure of attachments and selected context, independent of project
    // management. A reload starts a new workspace even with identical contents.
    record Scope(Object workspace,String project,String account,long session,boolean history,
                 boolean image,List<String> attached,List<String> automatic){
        Scope{
            attached=List.copyOf(attached);
            automatic=List.copyOf(automatic);
        }
        @Override public String toString(){return "Agent disclosure scope";}
    }

    boolean covers(Scope grant,Scope request){
        return this==AUTO&&grant!=null&&request!=null&&request.session>=0&&
            grant.workspace==request.workspace&&grant.project.equals(request.project)&&
            grant.account.equals(request.account)&&grant.session==request.session&&
            (!request.history||grant.history)&&(!request.image||grant.image)&&
            grant.attached.containsAll(request.attached)&&grant.automatic.containsAll(request.automatic);
    }
}
