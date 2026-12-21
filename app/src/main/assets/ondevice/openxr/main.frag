#version 450
layout(location=0) in vec2 uv;
layout(location=0) out vec4 color;
layout(push_constant) uniform Camera {
    vec4 eye, rotation, limits, settings, motion;
} c;
mat2 turn(float a){return mat2(cos(a),sin(a),-sin(a),cos(a));}
vec3 rotateBy(vec4 q,vec3 v){return v+2.*cross(q.xyz,cross(q.xyz,v)+q.w*v);}

// 世界空间射线和解析几何。每只眼睛用自己的位置与非对称视锥。
void main(){
    vec3 dir=normalize(vec3(mix(c.limits.x,c.limits.y,uv.x),mix(c.limits.z,c.limits.w,uv.y),-1.));
    dir=rotateBy(c.rotation,dir);
    float time=c.eye.w*c.settings.z;
    vec3 origin=c.eye.xyz;
    origin.xz+=c.motion.xy; // 只有虚拟场景应用摇杆位移。双眼和手部仍用真实追踪坐标。
    vec3 center=vec3(0.,-.06+.035*sin(time),-c.settings.x);
    vec3 mint=vec3(.12,1.,.87),violet=vec3(.63,.44,1.);
    vec3 sky=mix(vec3(.022,.032,.095),vec3(.17,.23,.43),exp(-6.*abs(dir.y+.08)));
    vec3 col=sky;
    float farT=100.;
    // 星点与刻度地面
    vec3 stars=dir*105.;
    float hash=fract(dot(floor(stars),vec3(.2357,.8321,.3489)));
    col+=vec3(.66,.79,1.)*smoothstep(.95,1.,hash)*(1.-smoothstep(.04,.18,length(fract(stars)-.5)));
    if(dir.y<-.01){
        float t=(-1.35-origin.y)/dir.y;
        vec2 p=origin.xz+dir.xz*t;
        vec2 grid=abs(fract(p*1.5+.5)-.5);
        float line=1.-smoothstep(.002,.006+t*.001,min(grid.x,grid.y));
        float d=length(p-center.xz);
        vec3 floorCol=vec3(.035,.054,.12)+line*vec3(.08,.22,.28)+.24*mint*exp(-d*d*1.2);
        floorCol+=violet*.8*exp(-abs(d-1.05)*74.);
        if(t>0.){col=mix(sky,floorCol,exp(-.002*t*t));farT=t;}
    }
    vec3 ro=origin-center,rd=dir;
    mat2 spin=turn(-.49*time-.62),tilt=turn(.48);
    ro.xz=spin*ro.xz;rd.xz=spin*rd.xz;
    ro.yz=tilt*ro.yz;rd.yz=tilt*rd.yz;
    // 立方体与发光边线。可修改边长、色板和每面的图案。
    vec3 inv=1./(rd+vec3(1e-7));
    vec3 a=-ro*inv,b=.255*abs(inv),lo=a-b,hi=a+b;
    float nearT=max(lo.x,max(lo.y,lo.z)),exitT=min(hi.x,min(hi.y,hi.z));
    if(nearT>0. && nearT<min(exitT,farT)){
        vec3 n=step(vec3(nearT),lo);
        vec3 hit=(ro+rd*nearT)/.255;
        vec2 p=n.x>.5?hit.yz:n.y>.5?hit.xz:hit.xy;
        float edge=max(abs(p.x),abs(p.y));
        vec3 base=mix(mint,violet,clamp(.5+.35*p.x+.25*p.y,0.,1.));
        float tile=abs(fract((p.x+p.y)*2.5)-.5);
        float ring=abs(length(p)-.51);
        col=base*(.28+dot(n,vec3(.08,.46,.24))+.06*smoothstep(.38,.47,tile));
        col+=base*.5*exp(-ring*37.)+.65*vec3(1.)*smoothstep(.963,.993,edge);
        col+=base*.8*exp(-abs(edge-.88)*95.);
        farT=nearT;
    }
    // 穿过立方体前后的轨道和卫星，保持双眼遮挡一致。
    for(int i=0;i<2;i++){
        vec3 o=origin-center,r=dir;
        mat2 roll=turn(i==0?.43:-.56);
        o.xy=roll*o.xy;r.xy=roll*r.xy;
        o.yz=turn(.26)*o.yz;r.yz=turn(.26)*r.yz;
        float radius=i==0?.65:.83;
        float t=-o.y/(r.y+1.e-7);
        vec3 ink=i==0?mint:vec3(1.,.52,.27);
        if(t>0. && t<farT){
            float dist=abs(length(o.xz+t*r.xz)-radius);
            col+=ink*(.82*exp(-dist*170.)+.24*exp(-dist*32.));
        }
        float angle=time*(i==0?.85:-.65)+float(i)*2.;
        vec3 v=o-vec3(cos(angle)*radius,0.,sin(angle)*radius);
        float depth=-dot(v,r);
        float d=length(v+depth*r);
        if(depth>0. && depth<farT){
            col+=ink*.46*exp(-abs(d-.044)*37.);
            if(d<.047){col=mix(vec3(1.),ink,smoothstep(0.,.047,d));farT=depth;}
        }
    }
    if(c.settings.y>.5)col=pow(max(col,vec3(0.)),vec3(2.2));
    color=vec4(col,1.);
}
