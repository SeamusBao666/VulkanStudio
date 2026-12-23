package dev.vklab.lab;

import android.content.Context;
import java.util.EnumMap;

/** Local preferences, snapshotted per task or external caller. Zero means no limit. */
final class AgentLimits {
    static final String GUIDE="用户明确要求时，可用 ui_list、ui_click 打开「AI → 通用设置」，单项调整或选「全部不限」「恢复默认」，点「保存限制」后对下次内置任务或新的 MCP、AppFunctions 执行授权生效。taskBudget 中上限为 0 表示不限。不要自行放宽限制。不能修改审批和授权。";
    enum Option {
        STEPS("任务步数","步",0,10,20,50,100),
        RUNS("编译运行","次",5,3,5,10,20),
        REPEATS("同一查询结果","次",3,2,3,5,10),
        ERRORS("连续指令错误","次",3,2,3,5,10),
        MINUTES("任务时长","分钟",15,5,15,30,60),
        CHARS("累计输入文本","万字符",16,8,16,32,64),
        IMAGES("附图请求","次",6,3,6,12,24);

        final String label,unit;
        final int initial;
        private final int[] values;
        Option(String label,String unit,int initial,int... choices){
            this.label=label;this.unit=unit;this.initial=initial;
            values=java.util.Arrays.copyOf(choices,choices.length+1);
        }
        int index(int value){
            for(int i=0;i<values.length;i++)if(values[i]==value)return i;
            throw new IllegalArgumentException(name());
        }
        int value(int index){return values[index];}
        String display(int value){return value==0?"不限":value+" "+unit;}
        String[] labels(){return java.util.Arrays.stream(values).mapToObj(this::display).toArray(String[]::new);}
    }
    private static final String PREFS="agent-limits";
    private final EnumMap<Option,Integer> limits=new EnumMap<>(Option.class);
    AgentLimits(Context context){
        this(context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getAll());
    }
    AgentLimits(java.util.Map<String,?> prefs){
        for(var option:Option.values()){
            int value=prefs.get(option.name()) instanceof Integer stored?stored:option.initial;
            limits.put(option,java.util.Arrays.stream(option.values).anyMatch(i->i==value)?value:option.initial);
        }
    }
    static void save(Context context,EnumMap<Option,Integer> values){
        var edit=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit();
        for(var option:Option.values()){
            int value=values.get(option);
            option.index(value);
            edit.putInt(option.name(),value);
        }
        edit.apply();
    }
    int get(Option option){return limits.get(option);}
    boolean reached(Option option,long count){return get(option)>0&&count>=get(option);}
    String summary(boolean external){
        StringBuilder text=new StringBuilder();
        for(var option:Option.values()){
            if(external&&(option==Option.IMAGES||option==Option.CHARS))continue;
            if(text.length()!=0)text.append("、");
            text.append(option.label).append(option.display(get(option)));
        }
        return text.toString();
    }
}
