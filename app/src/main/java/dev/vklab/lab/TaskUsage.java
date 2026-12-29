package dev.vklab.lab;

import org.json.JSONObject;
import static dev.vklab.lab.Protocol.obj;

/** Main-thread usage counters only. The taskBudget response key is retained for existing clients. */
final class TaskUsage {
    private long steps,runs,images,characters;

    void request(long length,boolean image){
        if(length<0)throw new IllegalArgumentException("negative length");
        step();
        characters+=length;
        if(image)images++;
    }
    long steps(){return steps;}
    void step(){steps++;}
    void startedRun(){runs++;}
    JSONObject agentState(){
        return obj("stepsUsed",steps,"runsUsed",runs,"imagesUsed",images,"charsUsed",characters);
    }
    JSONObject state(){return obj("stepsUsed",steps,"runsUsed",runs);}
}
