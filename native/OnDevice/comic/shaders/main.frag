#version 450
layout(set=0,binding=0) uniform sampler2D artwork;
layout(location=0) in vec2 texCoord;
layout(location=1) in vec3 worldNormal;
layout(location=2) in vec3 toEye;
layout(location=3) flat in vec4 material;
layout(location=0) out vec4 color;
layout(push_constant) uniform Camera {
    vec4 lens;
    vec4 fx;
    vec4 jitter;
} camera;

const vec3 INK=vec3(0.071,0.042,0.115);
const vec3 WINE=vec3(0.38,0.075,0.145);
const vec3 RED=vec3(0.89,0.105,0.105);
const vec3 ORANGE=vec3(1.0,0.355,0.055);
const vec3 GOLD=vec3(1.0,0.715,0.075);
const vec3 LEMON=vec3(1.0,0.918,0.32);
const vec3 WHITEHOT=vec3(1.0,0.998,0.852);
const vec3 CYAN=vec3(0.32,0.945,1.0);

float hash21(vec2 p){
    vec3 q=fract(vec3(p.xyx)*vec3(0.1031,0.1030,0.0973));
    q+=dot(q,q.yzx+33.33);
    return fract((q.x+q.y)*q.z);
}

float dots(vec2 p,float radius){
    vec2 q=vec2(p.x+p.y,p.y-p.x)*0.70710678;
    vec2 f=fract(q)-0.5;
    return 1.0-smoothstep(radius-0.055,radius+0.055,length(f));
}

vec3 backdrop(){
    vec2 p=(texCoord-camera.jitter.xy)*2.65/camera.lens.xy;
    float r=length(p);
    float t=camera.lens.w;
    float energy=camera.fx.z;
    float impact=camera.fx.w;
    float charge=camera.fx.x<0.0?smoothstep(-0.65,0.0,camera.fx.x):0.0;
    vec3 col=mix(vec3(0.102,0.111,0.255),vec3(0.023,0.031,0.087),smoothstep(0.12,1.78,r));
    col+=vec3(0.045,0.096,0.157)*exp(-2.15*r*r);
    col+=vec3(0.13,0.037,0.18)*exp(-2.0*dot(p-vec2(-0.35,0.10),p-vec2(-0.35,0.10)));
    col+=vec3(0.055,0.090,0.125)*(1.0-smoothstep(-1.3,1.25,p.y));
    // 半调印刷网点与漫画放射速度线。
    float screenDots=dots(p*35.0,0.265);
    col*=1.0-0.155*screenDots*smoothstep(0.32,1.18,r);
    float a=atan(p.y,p.x+0.000001);
    float sector=(a+3.14159265)*21.0;
    float id=floor(sector);
    float random=hash21(vec2(id,23.0+camera.jitter.z));
    float w=abs(fract(sector)-0.5);
    float start=0.48+random*0.85-0.21*impact;
    float cut=smoothstep(start,start+0.24,r);
    float blade=1.0-smoothstep(0.025,0.055+0.18*cut,w);
    float rays=cut*blade*(0.28+0.72*random);
    col+=rays*(0.18+1.4*impact)*vec3(0.145,0.175,0.25);
    float broad=pow(max(0.0,cos(a*17.0+0.15*sin(a*7.0))),8.0);
    col+=vec3(0.085,0.044,0.115)*broad*smoothstep(0.40,1.2,r)*(0.34+impact);
    // 空间中的零星蓝白亮点。
    vec2 tile=p*12.0;
    vec2 cell=floor(tile);
    float noise=hash21(cell);
    vec2 offset=vec2(hash21(cell+2.0),hash21(cell+11.0));
    vec2 dst=fract(tile)-mix(vec2(0.16),vec2(0.84),offset);
    float sparkle=(1.0-smoothstep(0.006,0.036+0.016*noise,length(dst)))*step(0.78,noise);
    col+=vec3(0.43,0.65,0.94)*sparkle*(0.62+0.35*sin(3.1*t+noise*60.0));
    // 爆炸照亮整个背景，而不是只改变火球本身。
    float halo=exp(-1.95*r*r);
    col+=vec3(0.73,0.235,0.045)*halo*energy;
    col+=vec3(0.20,0.055,0.023)*energy*exp(-0.53*r*r);
    col+=vec3(0.055,0.38,0.52)*halo*charge;
    float age=max(0.0,camera.fx.x);
    float shockRadius=1.88*(1.0-exp(-3.55*age));
    float shock=1.0-smoothstep(0.0,0.07,abs(r-shockRadius));
    col+=vec3(0.34,0.17,0.055)*shock*impact;
    col*=1.0-0.22*smoothstep(1.0,2.5,r);
    return col;
}

vec3 firePalette(float f){
    vec3 c=WINE;
    c=mix(c,RED,smoothstep(0.195,0.218,f));
    c=mix(c,ORANGE,smoothstep(0.355,0.382,f));
    c=mix(c,GOLD,smoothstep(0.545,0.575,f));
    c=mix(c,LEMON,smoothstep(0.745,0.777,f));
    c=mix(c,WHITEHOT,smoothstep(0.965,1.005,f));
    return c;
}

vec3 smokeColor(vec3 n,float nv,float light,float heat,float phase){
    float shade=light*0.60+nv*0.40;
    vec3 col=vec3(0.115,0.083,0.175);
    col=mix(col,vec3(0.205,0.155,0.275),smoothstep(0.015,0.055,shade));
    col=mix(col,vec3(0.337,0.265,0.405),smoothstep(0.37,0.41,shade));
    col=mix(col,vec3(0.505,0.404,0.54),smoothstep(0.665,0.705,shade));
    col=mix(col,vec3(0.665,0.545,0.65),smoothstep(0.873,0.922,shade));
    float reflected=clamp(0.50-n.y*0.56,0.0,1.0);
    float glow=clamp(heat+0.5,0.0,1.0)*reflected;
    col+=vec3(0.43,0.095,0.027)*glow;
    float rim=(1.0-smoothstep(0.26,0.43,nv))*smoothstep(0.17,0.25,nv);
    col+=rim*mix(vec3(0.15,0.095,0.18),vec3(0.57,0.20,0.055),glow);
    float dotInk=dots(gl_FragCoord.xy*(100.0/max(camera.jitter.w,1.0)),0.22);
    col*=1.0-0.19*dotInk*(1.0-smoothstep(0.14,0.6,shade));
    return col;
}

vec3 puffColor(vec3 n,vec3 v){
    float h=material.y;
    float phase=material.z;
    float age=max(camera.fx.x,0.0);
    vec3 p=vec3(0,0,9.5)-toEye;
    float nv=max(dot(n,v),0.0);
    vec3 key=normalize(vec3(-0.48,0.78,0.51));
    float light=dot(n,key);
    vec3 inward=normalize(vec3(0.0,0.15*age+0.43*age*age,1.65)-p+vec3(0.001));
    float wrap=dot(n,inward);
    float scallop=0.036*sin(n.x*7.5+phase+age*3.0)*cos(n.y*8.0-phase+n.z*3.0);
    float f=h+0.225*nv+0.092*light+0.088*wrap-0.119+scallop;
    vec3 smoke=smokeColor(n,nv,light,h,phase);
    vec3 fire=firePalette(f);
    vec3 col=mix(smoke,fire,smoothstep(0.115,0.205,f));
    // 卡通硬边高光和内侧的金色弧光。
    float gleam=dot(n,normalize(vec3(-0.39,0.64,0.66)));
    if(gleam>0.945&&f>0.33){
        col=mix(col,WHITEHOT,0.30*smoothstep(0.945,0.975,gleam));
    }
    float edge=0.227+0.023*sin(phase*3.1);
    vec3 ink=mix(INK,vec3(0.43,0.065,0.075),smoothstep(0.25,0.65,h));
    ink=mix(ink,vec3(0.96,0.29,0.045),smoothstep(0.68,1.08,h));
    if(material.w>1.5)ink=mix(ORANGE,GOLD,0.6);
    col=mix(ink,col,smoothstep(edge-0.022,edge+0.017,nv));
    if(h>0.42&&nv>edge+0.03&&nv<edge+0.084){
        col=mix(col,ORANGE,0.32);
    }
    return col;
}

vec3 blockColor(vec3 n,vec3 v){
    vec4 texel=textureLod(artwork,texCoord,0.0);
    vec3 paint=mix(vec3(0.08,0.25,0.52),texel.rgb,texel.a);
    float heat=material.y;
    bool shard=material.w>0.5;
    float nv=max(dot(n,v),0.0);
    float sun=dot(n,normalize(vec3(-0.44,0.80,0.56)));
    float toon=0.47+0.30*step(-0.08,sun)+0.31*step(0.49,sun);
    vec3 col=paint*toon;
    float rim=1.0-smoothstep(0.16,0.40,nv);
    vec2 q=abs(texCoord-0.5);
    float border=1.0-smoothstep(0.014,0.028,0.5-max(q.x,q.y));
    float diamond=1.0-smoothstep(0.012,0.026,abs(q.x+q.y-0.218));
    if(shard){
        col=mix(col*vec3(0.77,0.71,0.93),vec3(0.32,0.102,0.115),0.36*heat);
        col+=vec3(0.85,0.24,0.03)*heat*(0.22+0.78*border);
        col=mix(col,LEMON,rim*heat*0.88);
        if(nv<0.115)col=INK;
    }else{
        col+=CYAN*(0.12+0.26*heat)*rim;
        float energy=max(diamond,border);
        col=mix(col,CYAN,energy*(0.24+0.70*heat));
        col=mix(col,WHITEHOT,pow(heat,4.0)*(0.19+0.72*energy));
        if(nv<0.105)col=vec3(0.025,0.059,0.125);
    }
    return col;
}

vec3 lanceColor(vec3 n,vec3 v){
    float nv=abs(dot(n,v));
    float u=texCoord.x;
    float hot=material.y;
    float variant=material.w;
    if(variant>1.5){
        return mix(ORANGE,WHITEHOT,smoothstep(0.0,0.68,nv+0.22*(1.0-u)));
    }
    if(variant>0.5){
        vec3 col=mix(RED,GOLD,step(0.28,nv));
        col=mix(col,WHITEHOT,smoothstep(0.63,0.77,nv)*(1.0-u));
        return mix(WINE,col,0.55+0.45*hot);
    }
    vec3 col=mix(RED,ORANGE,step(0.18,nv));
    col=mix(col,GOLD,step(0.44,nv));
    col=mix(col,LEMON,step(0.73,nv));
    col=mix(col,WHITEHOT,step(0.89,nv)*(1.0-u));
    if(nv<0.12)col=vec3(0.29,0.045,0.095);
    return col;
}

vec3 orbitColor(){
    float a=texCoord.x*6.28318530718;
    float phase=material.z;
    float type=material.w;
    float band=texCoord.y;
    float d=sin(3.0*a+phase)+0.38*cos(8.0*a-phase*1.4);
    if(type>0.5&&d< -0.47)discard;
    if(type>2.5&&cos(a*5.0+phase)<-0.30)discard;
    if(type<0.5){
        vec3 col=band>0.54?ORANGE:GOLD;
        if(band<0.13)col=LEMON;
        if(band< -0.42)col=WHITEHOT;
        return col;
    }
    if(type<1.5)return mix(ORANGE,LEMON,step(-0.1,band));
    if(type<2.5)return mix(vec3(0.12,0.60,0.95),vec3(0.79,1.0,1.0),step(-0.30,band));
    return mix(CYAN,vec3(0.91,1.0,1.0),step(0.15,band));
}

void main(){
    int kind=int(material.x+0.5);
    vec3 rgb;
    if(kind==0){
        rgb=backdrop();
    }else if(kind==4){
        rgb=orbitColor();
    }else if(kind==5){
        vec3 edge=material.w>0.5?CYAN:mix(ORANGE,GOLD,material.y);
        rgb=mix(WHITEHOT,edge,smoothstep(0.42,0.82,texCoord.x));
        if(material.w>0.5)rgb=mix(vec3(0.91,1.0,1.0),edge,smoothstep(0.43,0.90,texCoord.x));
    }else{
        vec3 n=normalize(worldNormal);
        vec3 v=normalize(toEye);
        if(kind==1)rgb=blockColor(n,v);
        else if(kind==2)rgb=puffColor(n,v);
        else rgb=lanceColor(n,v);
    }
    // 爆发最初几十毫秒的暖白闪光。
    float flash=camera.fx.y;
    rgb=mix(rgb,vec3(1.0,0.925,0.69),flash*(kind==0?0.68:0.47));
    rgb=clamp(rgb,0.0,1.0);
    if(camera.lens.z>0.5)rgb=pow(rgb,vec3(2.2));
    color=vec4(rgb,1.0);
}
