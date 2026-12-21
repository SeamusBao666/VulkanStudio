#version 450
// 只在平面窗口右上角绘制。左边的头显在打开后变为关闭符号。
layout(location=0) in vec2 uv;
layout(location=0) out vec4 color;
layout(push_constant) uniform Camera {vec4 eye, rotation, limits, settings, motion;} c;
float stroke(vec2 p,vec2 a,vec2 b){
    vec2 v=b-a;
    return length(p-a-v*clamp(dot(p-a,v)/dot(v,v),0.,1.));
}
float box(vec2 p,vec2 halfSize,float radius){
    vec2 q=abs(p)-halfSize+radius;
    return length(max(q,0.))+min(max(q.x,q.y),0.)-radius;
}
void main(){
    vec2 p=(uv-.5)*vec2(2.5,1.);
    float aa=fwidth(p.y)*.68;
    bool isOpen=c.settings.w>1.5;
    float edge=box(p,vec2(1.2,.45),.25);
    vec3 accent=isOpen?vec3(.84,.79,1.):vec3(.38,1.,.88);
    vec3 ink=isOpen?vec3(.38,.22,.8):vec3(.044,.094,.177);
    ink+=.07*(.5-p.y);
    ink=mix(ink,accent,smoothstep(-.028-aa,-.028+aa,edge));
    vec2 q=p+vec2(.61,0);
    q.x=abs(q.x);
    float icon;
    if(isOpen)icon=stroke(abs(q),vec2(0),vec2(.168))-.041;
    else{
        float mask=max(box(q,vec2(.33,.198),.088),.122-length(q-vec2(0,.205)));
        icon=min(abs(mask)-.029,length(q-vec2(.161,0))-.057);
    }
    float v=stroke(vec2(abs(p.x-.106),p.y),vec2(0,.204),vec2(.166,-.204));
    vec2 r=p-vec2(.46,0);
    float stem=stroke(r,vec2(0,-.204),vec2(0,.204));
    float arc=abs(length(vec2(max(0.,r.x-.16),r.y+.092))-.112);
    float leg=stroke(r,vec2(.148,.02),vec2(.29,.204));
    float letters=min(min(v,stem),min(max(arc,-r.x),leg))-.041;
    ink=mix(ink,isOpen?vec3(1.):accent,1.-smoothstep(-aa,aa,icon));
    ink=mix(ink,vec3(1.),1.-smoothstep(-aa,aa,letters));
    if(c.settings.y>.5)ink=pow(ink,vec3(2.2));
    color=vec4(ink,1.-smoothstep(-aa,aa,edge));
}
