#version 450
layout(location=0) in vec2 uv;
layout(location=0) out vec4 color;
layout(push_constant) uniform Camera {vec4 eye, rotation, limits, settings, motion;} c;

// 正交相机俯视 30°。球、圆锥台和底座直接求交，拖动改变摇杆轴线。
const vec3 rd=vec3(0.,-.5,-.8660254), up=vec3(0.,.8660254,-.5);
const vec3 key=vec3(-.455,.823,.34);
const vec3 pivot=vec3(0,-.076,0);
vec3 ro,normal;
float depth=4.;
int material=0;
float aa;
float sat(float x){return clamp(x,0.,1.);}
float hash(vec2 p){vec3 k=fract(p.xyx*.1031);k+=dot(k,k.yzx+33.33);return fract((k.x+k.y)*k.z);}
float noise(vec2 p){
    vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);
    return mix(mix(hash(i),hash(i+vec2(1,0)),f.x),mix(hash(i+vec2(0,1)),hash(i+1.),f.x),f.y);
}
void hit(float t,vec3 n,int m){if(t>0.&&t<depth){depth=t;normal=n;material=m;}}
void sphere(vec3 p,float r){
    vec3 o=ro-p;
    float t=-dot(o,rd);
    vec3 d=o+rd*t;
    float s=r*r-dot(d,d);
    if(s>0.){t-=sqrt(s);hit(t,normalize(o+rd*t),3);}
}
// 截锥侧面与顶盖，轴向 a 到 b
void cone(vec3 a,vec3 b,float ra,float rb,int m){
    vec3 u=normalize(b-a),o=ro-a;
    float len=length(b-a),k=(rb-ra)/len;
    float h=dot(o,u),y=dot(rd,u);
    vec3 p=o-h*u,v=rd-y*u;
    float radius=ra+k*h;
    float A=dot(v,v)-k*k*y*y,B=dot(p,v)-radius*k*y,C=dot(p,p)-radius*radius;
    float D=B*B-A*C;
    if(D>0.&&abs(A)>1.e-6){
        float t=(-B-sqrt(D))/A, height=h+t*y;
        if(height>=0.&&height<=len)hit(t,normalize(p+t*v-(ra+k*height)*k*u),m);
    }
    if(y<-.0001){
        float t=(len-h)/y;
        vec3 d=p+t*v;
        if(dot(d,d)<=rb*rb)hit(t,u,m);
    }
}
float rect(vec2 p,vec2 halfSize,float r){
    vec2 d=abs(p)-halfSize+r;
    return min(max(d.x,d.y),0.)+length(max(d,0.))-r;
}
// 黑色圆角方座，顶部和侧面在倒角处反射不同的条形灯。
float plinth(vec3 p){
    vec2 xz=mat2(.982,-.189,.189,.982)*p.xz;
    vec2 d=vec2(rect(xz,vec2(.264,.183),.051),abs(p.y+.263)-.028);
    return length(max(d,0.))+min(max(d.x,d.y),0.)-.014;
}
void base(){
    float t=(-.221-ro.y)/rd.y;
    for(int i=0;i<15;i++){
        vec3 p=ro+t*rd;
        float d=plinth(p);
        if(t>depth||p.y<-.307||d>.19)return;
        if(d<.00025){
            vec2 e=vec2(.0004,0);
            vec3 n=vec3(plinth(p+e.xyy)-plinth(p-e.xyy),plinth(p+e.yxy)-plinth(p-e.yxy),
                        plinth(p+e.yyx)-plinth(p-e.yyx));
            hit(t,normalize(n),1);return;
        }
        t+=d;
    }
}
void collar(float lo,float hi,float r,float s){cone(vec3(0,lo,0),vec3(0,hi,0),r,s,1);}
float arrow(vec2 p){
    p.y-=.452;
    return 1.-smoothstep(.003,.003+aa,abs(p.y+.74*abs(p.x))+.8*max(0.,abs(p.x)-.025));
}
void main(){
    vec2 size=c.motion.zw;
    float extent=min(size.x,size.y);
    aa=1.25/extent;
    vec2 p=(uv-.5)*vec2(size.x,-size.y)/extent;
    vec2 move=c.motion.xy;
    float power=length(move);
    vec2 goal=vec2(move.x,-move.y);
    vec3 teal=vec3(.26,.96,.85),amber=vec3(1.,.49,.19);
    vec3 col=mix(vec3(.026,.044,.086),vec3(.10,.18,.254),exp(-3.5*dot(p,p)));
    float r=length(p);
    vec2 dots=fract(p*22.+.5)-.5;
    col+=vec3(.07,.105,.14)*(1.-smoothstep(.012,.046,length(dots)));
    col+=vec3(.055,.09,.118)*(1.-smoothstep(.0007,.0007+aa,abs(r-.395)));
    if(abs(r-.395)<.016){
        float a=atan(p.y,p.x);
        float f=abs(fract(a*12.732395+.5)-.5);
        float mark=1.-smoothstep(.026,.026+aa*30.,f);
        float shine=pow(max(0.,dot(p/r,goal/max(.001,power))),16.)*power;
        col+=mix(vec3(.09,.15,.19),amber,shine)*mark;
    }
    vec4 arrows=vec4(arrow(p),arrow(-p),arrow(p.yx),arrow(-p.yx));
    vec4 drive=max(vec4(goal.y,-goal.y,goal.x,-goal.x),vec4(0));
    col+=teal*.68*dot(arrows,vec4(1))+vec3(.76,.2,.1)*dot(arrows,drive);
    // 椭圆接触阴影
    vec2 ground=(p-vec2(.02,-.29))*vec2(3.55,7.);
    col*=1.-.82*exp(-dot(ground,ground));
    if(abs(p.x)<.36&&abs(p.y)<.44){
        ro=vec3(p.x,0,0)+up*p.y-rd*1.5;
        vec3 axis=vec3(.59*move.x,sqrt(1.-.3481*power*power),.59*move.y);
        vec3 ball=pivot+.337*axis;
        sphere(ball,.138);
        cone(pivot-axis*.026,ball,.045,.064,2);
        if(p.y<.05){
            collar(-.225,-.208,.174,.183);
            collar(-.208,-.144,.183,.175);
            collar(-.144,-.133,.175,.163);
            collar(-.133,-.121,.098,.093);
            collar(-.121,-.105,.087,.079);
            collar(-.105,-.087,.071,.062);
            if(p.y<-.09)base();
        }
        if(material!=0){
            vec3 pos=ro+rd*depth,N=normal;
            vec3 halfway=normalize(key-rd);
            float top=sat(dot(key,N)),rim=pow(1.-sat(dot(-rd,N)),3.);
            vec3 reflection=reflect(rd,N);
            if(material==1){
                float side=sat(dot(N,normalize(vec3(.7,.15,.65))));
                float strip=exp(-100.*pow(abs(reflection.x)-.68,2.));
                col=vec3(.046,.057,.078)+vec3(.135,.153,.178)*top+vec3(.02,.04,.07)*side;
                col+=vec3(.43,.52,.65)*strip*(1.-abs(N.y))*.64;
                col+=vec3(.19,.28,.4)*rim+vec3(.7)*pow(sat(dot(N,halfway)),56.);
                col*=.53+.47*smoothstep(.04,.19,length(pos.xz-.03*move));
                if(pos.y<-.219&&pos.y>-.227)col+=vec3(.045,.06,.08);
                if(pos.y>-.192&&pos.y<-.188)col+=mix(teal,amber,power)*.84;
            }else{
                vec2 st=vec2(dot(pos,vec3(1,.3,.63)),dot(pos,vec3(-.58,1,.35)));
                float grain=noise(st*292.)-.5;
                vec3 hot=vec3(1.,.395,.11),shade=vec3(.48,.102,.029);
                col=mix(shade,hot,pow(top,.68));
                col+=vec3(.18,.077,.025)*sat(N.y+.33);
                float light=sat(dot(N,halfway));
                col+=vec3(1.,.865,.72)*(.39*pow(light,19.)+.31*pow(light,124.));
                col+=vec3(.34,.42,.54)*rim*sat(.65+N.y);
                col+=grain*(.047+.072*top);
                if(material==2){
                    float height=dot(pos-pivot,axis);
                    col*=.53+.37*smoothstep(-.01,.07,height)-.27*smoothstep(.11,.21,height);
                }else{
                    float seam=abs(dot(pos-ball,axis));
                    col*=.94+.06*smoothstep(.0003,.0016,seam);
                }
            }
        }
    }
    if(c.settings.y>.5)col=pow(max(col,vec3(0.)),vec3(2.2));
    color=vec4(col,1.);
}
