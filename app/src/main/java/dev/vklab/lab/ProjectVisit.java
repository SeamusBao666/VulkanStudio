package dev.vklab.lab;

import java.io.IOException;
import java.util.Set;

/** One task-local return point. The caller owns the grant and commits the switch
 * only after the ordinary before.json backup succeeds. */
record ProjectVisit(Project saved,StudioOperator.Snapshot draft,Set<String> protectedPaths){
    record Switch(Project next,ProjectVisit suspended,boolean returning){}
    boolean dirty(){return !saved.sameContents(draft.project());}

    static Switch prepare(StudioActivity a,Project saved,ProjectVisit current,EditGuard guard)throws IOException{
        Project draft=a.current();
        if(!a.getFileStreamPath(saved.key()).isFile())
            throw new IOException(a.getString(R.string.ui_cannot_read_project_current_work_kept));
        if(saved.name.equals(draft.name)){
            if(a.atRisk()||!a.standardInput().isEmpty()||!saved.sameContents(draft))
                throw new IOException("已经在此工程。要重新载入，请先核对并处理当前草稿。");
            return new Switch(saved,current,false);
        }
        if(current!=null){
            if(a.atRisk())throw new IOException("已有暂存工程，请先保存当前草稿再切换。");
            if(!a.standardInput().isEmpty())throw new IOException("请先保留或清空参考工程的标准输入，再返回暂存工程。");
            if(!current.saved.name.equals(saved.name))return new Switch(saved,current,false);
            saved.checkSaveTarget(a,current.saved);
            return new Switch(current.draft.project().copy(),null,true);
        }
        Project baseline=a.savedSnapshot();
        if(baseline==null||!a.getFileStreamPath(draft.key()).isFile()){
            if(a.atRisk()||!a.standardInput().isEmpty())throw new IOException("当前草稿尚无可返回的存档，请先保存再切换。");
            return new Switch(saved,null,false);
        }
        return new Switch(saved,suspend(a,baseline,guard),false);
    }
    static ProjectVisit suspend(StudioActivity a,Project baseline,EditGuard guard)throws IOException{
        var draft=a.current();
        draft.checkSaveTarget(a,baseline);
        var paths=EditGuard.differences(baseline,draft);
        paths.addAll(guard.paths());
        var snapshot=new StudioOperator.Snapshot(draft.copy(),a.activePath(),a.standardInput(),a.ratePreference());
        return new ProjectVisit(baseline,snapshot,Set.copyOf(paths));
    }
}
