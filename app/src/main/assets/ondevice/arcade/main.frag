#version 450
layout(push_constant) uniform Harbor {
    vec4 screen,ship,stats;
    vec4 objects[5]; // 每个物体的中心、朝向、类型
};
layout(location=0) out vec4 color;
float box(vec2 p, vec2 halfSize, float r) {
    vec2 d=abs(p)-halfSize+r;
    return min(max(d.x,d.y),0.)+length(max(d,0.))-r;
}
float ink(float d){return 1.-smoothstep(-.8,.8,d);}
float hash(vec2 p){
    vec3 a=fract(p.xyx*vec3(.1031,.1030,.0973));
    a+=dot(a,a.yzx+33.33);
    return fract((a.x+a.y)*a.z);
}
// 七段数码显示。p 以数值中心为原点，坐标单位是像素。
float digits(vec2 p, int score, int count, float h) {
    const int codes[10]=int[](63,6,91,79,102,109,125,7,127,111);
    float w=h*.76;
    int place=int(floor(float(count)*.5-p.x/w));
    if(place<0 || place>=count || abs(p.y)>.62*h) return 0.;
    for(int i=0;i<place;++i) score/=10;
    int code=codes[score%10];
    p.x+=(float(place)-.5*float(count-1))*w;
    int row=p.y<-.23*h?1:p.y>.23*h?8:64;
    int side=p.x<0.?(p.y<0.?32:16):(p.y<0.?2:4);
    float a=box(vec2(p.x,abs(p.y)-(row==64?0.:.44*h)),vec2(.206,.062)*h,.037*h);
    float b=box(abs(p)-vec2(.23,.22)*h,vec2(.061,.174)*h,.034*h);
    return max((code&row)!=0?ink(a):0.,(code&side)!=0?ink(b):0.);
}
vec4 result(vec3 c){
    c=clamp(c,0.,1.);
    return vec4(screen.w>.5?pow(c,vec3(2.2)):c,1.);
}
const vec3 aqua=vec3(.035,.85,1),gold=vec3(1,.58,.084),red=vec3(1,.065,.23);
const vec3 deep=vec3(.014,.03,.102);
void main(){
    vec2 p=gl_FragCoord.xy,s=screen.xy,uv=p/s;
    float t=stats.z,h=s.y,u=min(s.x,s.y);
    vec3 c=vec3(.008,.017,.061)+vec3(.032,.022,.11)*uv.y;
    // 星轨和一颗有薄大气层的行星。
    vec2 m=(p-s*vec2(.84,.195))/u;
    float r=length(m);
    c+=vec3(.185,.093,.48)*exp(-r*4.);
    if(r<.25)c=mix(vec3(.13,.10,.39),vec3(.019,.016,.119),smoothstep(-.21,.06,m.x-m.y*.36));
    c+=vec3(.27,.17,.59)*exp(-abs(r-.25)*117.);
    float ring=length(vec2(m.x,(m.y+.34*m.x)*4.));
    if(m.y+.34*m.x>0. || r>.25)c+=vec3(.49,.43,.95)*ink((abs(ring-.34)-.003)*u);
    for(int i=0;i<2;++i) {
        float a=.08+.039*i;
        vec2 tile=(p-vec2(0.,(t*.053+.12*stats.w)*h*(i+1)))/(u*a);
        float k=hash(floor(tile));
        vec2 spark=fract(tile)-vec2(.08+.84*k,.5);
        c+=vec3(.57,.74,1)*ink(box(spark*u*a,vec2(.83,(.001+.011*i*k)*u),.7))*(.14+.56*k);
    }
    // 能晶和地雷的距离场。碰撞运算与这里都以屏幕高度为单位。
    for(int j=0;j<5;++j){
        vec4 item=objects[j];
        vec2 q=(p-item.xy*s)/h;
        float dist=length(q);
        if(dist>.113) continue;
        float a=item.z+t*1.7;
        if(item.w>.5) {
            float d=abs(q.x)+abs(q.y),rad=.035+.003*sin(t*4.+item.z);
            c+=gold*.79*exp(-dist*36.);
            if(d<rad) c=q.x<0.?vec3(1,.86,.31):gold;
            if(d<rad*.53)c=vec3(1,.97,.74);
            if(d<rad*.24)c=vec3(1);
        }else{
            vec2 v=mat2(cos(a),sin(a),-sin(a),cos(a))*q;
            float d=min(box(v,vec2(.041),.008),box(.7071*vec2(v.x-v.y,v.x+v.y),vec2(.041),.008));
            c+=red*.55*exp(-abs(d)*60.);
            c=mix(c,red,ink(d*h));
            if(dist<.032)c=vec3(.18,.006,.082);
            if(dist<.016+.003*sin(a*4.))c=vec3(1,.27,.32);
            if(dist<.007)c=vec3(1,.83,.71);
        }
    }
    vec2 q=(p-ship.xy*s)/h;
    float pulse=sin(t*18.);
    vec3 glow=ship.z>0. && pulse>0.?red:(ship.w>0.?gold:aqua);
    if(length(q)<.146){
        c+=glow*.54*exp(-length(q)*17.);
        if(q.y>.037 && abs(q.x)<.31*(.102+.008*pulse-q.y))c=glow;
        if(q.y>.037 && abs(q.x)<.27*(.081-q.y))c=vec3(1);
        float wing=abs(q.x);
        if(wing<.6*(q.y+.055) && q.y<.028+wing*.43)c=glow;
        if(wing<.55*(q.y+.04) && q.y<.029+wing*.42)c=deep;
        if(wing<.25*(q.y+.074) && q.y<.035)c=vec3(.92,.98,1);
        if(wing<.26*(q.y+.046) && q.y<.016)c=vec3(.14,.34,.79);
        if(abs(q.y-.033)<.005 && wing<.026)c=glow;
        if(length(vec2(wing-.054,q.y-.045))<.006)c=vec3(1);
    }
    if(stats.x>0.){
        if(uv.y<.117)c=vec3(.014,.027,.074);
        c+=aqua*.33*ink(abs(p.y-.117*h)-.93);
        if(abs(p.x-.052*u)+abs(p.y-.058*h)<.024*u)c=gold;
        c+=digits(p-vec2(.158*u,.058*h),int(stats.y),3,.053*u);
        for(int i=0;i<3;++i){
            vec2 life=(p-vec2(s.x-u*(.165-.058*i),.058*h))/u;
            if(abs(life.x)<.52*(life.y+.024) && life.y<.018)c=stats.x>float(i)?aqua:vec3(.1,.16,.28);
        }
    }else{
        c*=.28;
        vec2 panel=(p-.5*s)/u;
        if(box(panel,vec2(.32,.24),.036)<0.)c=deep;
        if(abs(panel.y+.191)<.005 && abs(panel.x)<.072)c=red;
        c+=digits(p-s*vec2(.5,.5)+vec2(0,.078*u),int(stats.y),3,.12*u);
        panel.y-=.104;
        if(length(panel)<.073+.006*sin(6.*t))c=aqua;
        if(panel.x>-.021 && abs(panel.y)<.57*(.043-panel.x))c=deep;
    }
    color=result(c);
}
