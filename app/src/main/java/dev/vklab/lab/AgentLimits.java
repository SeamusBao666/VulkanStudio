package dev.vklab.lab;

import android.content.Context;
import java.util.EnumMap;

/** Local preferences, snapshotted per task or external caller. Zero means no limit. */
final class AgentLimits {
    static final String GUIDE="任务预算不授予权限。taskBudget 上限为 0 表示未设上限。仅按用户明确要求可在「AI → 通用设置」调整运行次数和时长，保存后对下次任务或新授权生效。不能修改审批或授权。";
    enum Option {
        RUNS(R.string.ui_build_and_run,R.string.ui_times,3,5,8,10,20),
        MINUTES(R.string.ui_task_duration,R.string.ui_min,5,15,20,30,60),
        STEPS(R.string.ui_task_steps,R.string.ui_steps,10,20,50,100),
        REPEATS(R.string.ui_identical_results,R.string.ui_times,2,3,4,5,10),
        ERRORS(R.string.ui_consecutive_errors,R.string.ui_times,2,3,4,5,10),
        CHARS(R.string.ui_total_input,R.string.ui_10k_chars,8,16,20,32,64),
        IMAGES(R.string.ui_requests_with_images,R.string.ui_times,3,6,8,12,24,48);

        final int label,unit;
        boolean offered(){return this==RUNS||this==MINUTES;}
        private final int[] values;
        Option(int label,int unit,int... choices){
            this.label=label;this.unit=unit;
            values=java.util.Arrays.copyOf(choices,choices.length+1);
        }
        boolean internal(){return this==CHARS||this==IMAGES;}
        String key(String channel){return internal()?channel+"."+name():name();}
        int index(int value){
            for(int i=0;i<values.length;i++)if(values[i]==value)return i;
            throw new IllegalArgumentException(name());
        }
        int value(int index){return values[index];}
        String display(Context a,int value){return value==0?a.getString(R.string.ui_unlimited):value+" "+a.getString(unit).trim();}
        String[] labels(Context a){return java.util.Arrays.stream(values).mapToObj(v->display(a,v)).toArray(String[]::new);}
    }
    private static final String PREFS="agent-limits";
    private final EnumMap<Option,Integer> limits=new EnumMap<>(Option.class);
    static String manufacturer(ApiVendor vendor){return (vendor==null?ApiVendor.OPENAI:vendor).name();}
    private Context context;
    AgentLimits(Context context){
        this(context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getAll(),manufacturer(ApiVendor.selected));
        this.context=context.getApplicationContext();
    }
    AgentLimits(java.util.Map<String,?> prefs){this(prefs,ApiVendor.OPENAI.name());}
    AgentLimits(java.util.Map<String,?> prefs,String channel){
        for(var option:Option.values()){
            // Keep pre-0.17.4 settings as the fallback until this provider has its own value.
            Object saved=prefs.get(option.key(channel));
            if(saved==null&&option.internal())saved=prefs.get(option.name());
            // Preserve positive historical values even when no longer in the menu.
            limits.put(option,saved instanceof Integer stored&&stored>0?stored:0);
        }
    }
    void save(Context context,String channel,EnumMap<Option,Integer> values){
        var edit=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit();
        for(var option:values.keySet()){
            int value=values.get(option);
            if(value==get(option))continue;
            if(!option.offered()&&value!=0)throw new IllegalArgumentException(option.name());
            option.index(value);
            edit.putInt(option.key(channel),value);
        }
        edit.apply();
    }
    int get(Option option){return limits.get(option);}
    boolean reached(Option option,long count){return get(option)>0&&count>=get(option);}
    String summary(boolean external){
        StringBuilder text=new StringBuilder();
        for(var option:Option.values()){
            if(get(option)==0||external&&option.internal())continue;
            if(text.length()!=0)text.append("、");
            if(context==null)text.append(option.name()).append('=').append(get(option));
            else text.append(context.getString(option.label)).append(" ").append(option.display(context,get(option)));
        }
        if(text.length()==0&&context!=null)return context.getString(R.string.ui_unlimited);
        return text.toString();
    }
}
