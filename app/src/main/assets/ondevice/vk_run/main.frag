#version 450
layout(push_constant) uniform Run {vec4 screen,run,info;};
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
float level(int i){
    const float levels[6]=float[](0,-22,5,-10,-32,0);
    return levels[i%6];
}
const vec3 mint=vec3(.11,.97,.96),coral=vec3(1,.15,.29),gold=vec3(1,.62,.09);
void main(){
    vec2 s=screen.xy,p=gl_FragCoord.xy,uv=p/s;
    float t=screen.z,travel=run.x,u=min(s.x,s.y);
    vec3 c=mix(vec3(.028,.031,.135),vec3(.47,.15,.57),pow(uv.y,1.2));
    // 远景滚动得更慢，形成视差。
    vec2 star=(p+vec2(travel*.042,0.))/(.082*u);
    float rand=hash(floor(star));
    c+=vec3(.74,.91,1)*ink(length(fract(star)-vec2(rand,.6))*.082*u-1.45*rand)
       *(.55+.35*sin(4.*t+rand*80.));
    vec2 m=(p-s*vec2(.782,.231))/(u*.142);
    float r=length(m);
    c+=vec3(.49,.11,.04)*exp(-r*1.45);
    c=mix(c,mix(vec3(1,.79,.38),vec3(1,.2,.3),.55+.43*m.y+.07*sin(17.*m.y)),ink((r-1.)*u*.142));
    float ring=length(vec2(m.x,(m.y+.31*m.x)*4.));
    if(r>1. || m.y+.31*m.x>0.) c+=vec3(.97,.65,.44)*ink((abs(ring-1.56)-.075)*.142*u);
    for(int i=0;i<2;++i){
        float d=abs(fract(uv.x*3.45+travel*(.0006+.00042*i)+.34*i)-.5);
        if(uv.y>.435+.127*i+d*.41) c=i==0?vec3(.102,.067,.28):vec3(.05,.04,.16);
    }
    // 把像素转换到与 C++ 碰撞相同的世界坐标。
    float W=clamp(635.+201.*s.x/s.y,700.,980.),zoom=s.x/W,H=s.y/zoom;
    float scaleY=min(H/540.,1.65);
    vec2 a=p/zoom-vec2(.19*W,.692*H);
    float world=a.x+travel;
    int i=max(0,int(floor((world+172.)/680.)));
    float x=world-float(i)*680.,base=level(i),y=a.y-base*scaleY;
    float tower=126.+float(i%3)*11.,tip=(46.+float(i%4)*4.)*scaleY;
    if(x>=-172. && x<=392. && y>=0. && y<80.){
        c=vec3(.04,.1,.26)+vec3(.01,.15,.24)*(1.-y/80.);
        if(y<12.) c=y<4.?vec3(.95,1,1):mint;
        if(y>18.) c+=.038*step(.42,fract((x-y)/32.));
        float dx=min(abs(x-tower+129.),abs(x-321.));
        if(dx<18.) c+=mint*ink((abs(y-40.-dx)-4.)*zoom);
    }
    if(y<=0. && y>=-tip && abs(x-tower)<30.*(1.+y/tip)){
        c=x<tower?vec3(1,.48,.46):coral;
        if(abs(x-tower)+abs(y+tip*.3)<6.) c=vec3(1);
    }
    for(int j=0;j<2;++j){
        if(float(2*i+j)<=info.x) continue;
        float gy=(j==0?base:.5*(base+level(i+1)))-161.+4.*sin(t*4.+float(i+j));
        vec2 q=vec2(x-(j==0?tower:450.),a.y-gy*scaleY);
        float d=abs(q.x)+abs(q.y);
        c+=gold*.57*exp(-length(q)/20.);
        if(d<19.) c=d<9.?vec3(1,.99,.65):gold;
    }
    // 跑者。头盔、护目镜、发光围巾和前后错开的脚。
    float k=clamp(H/520.,.65,1.45), aa=zoom*k;
    vec2 b=(a-vec2(0,run.y*scaleY))/k;
    float stepX=info.z>.5?8.*sin(travel*.10):7.;
    vec3 scarf=info.y>0.?gold:mint;
    if(length(b)<119.){
        c=mix(c,vec3(.21,.49,.92),ink(box(b+vec2(3,26),vec2(16,15),6.)*aa));
        c=mix(c,vec3(.28,.66,1),ink(box(b+vec2(12.-stepX,8),vec2(11,7),5.)*aa));
        c=mix(c,vec3(1),ink(box(b+vec2(stepX-10.,8),vec2(11,7),5.)*aa));
        c=mix(c,scarf,ink(box(b+vec2(22,35.+4.*sin(t*9.+b.x*.08)),vec2(36,5),4.)*aa));
        c=mix(c,vec3(.92,.98,1),ink(box(b+vec2(-3,54),vec2(28,19),12.)*aa));
        c=mix(c,vec3(.01,.03,.13),ink(box(b+vec2(-11,53),vec2(20,12),9.)*aa));
        c=mix(c,scarf,ink(box(vec2(abs(b.x-14.)-7.,b.y+53.),vec2(2.7,6),2.)*aa));
        c=mix(c,scarf,ink((length(b+vec2(20,52))-7.)*aa));
    }
    if(run.z>1.5) c*=.37;
    vec2 center=run.z>1.5?vec2(.5,.41):vec2(.144,.104);
    vec2 counter=p-s*center;
    float dh=u*(run.z>1.5?.11:.062);
    c+=digits(counter,int(run.w),2,dh);
    if(abs(counter.x+1.21*dh)+abs(counter.y)<.35*dh)c=gold;
    if(run.z!=1.){
        vec2 q=p-s*vec2(.5,run.z>1.5?.598:.894);
        q/=u*.063;
        vec3 tint=run.z>2.5?gold:run.z>1.5?coral:mint;
        if(length(q)<1.23+.085*sin(t*4.))c+=tint*.18;
        if(length(q)<1.)c=tint;
        if(q.x>-.28 && abs(q.y)<.64*(.47-q.x))c=vec3(.025,.04,.15);
    }
    color=result(c);
}
