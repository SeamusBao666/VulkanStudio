#version 450
layout(location=0) in vec2 uv;
layout(location=0) out vec4 color;
layout(push_constant) uniform Camera {vec4 eye, rotation, limits, settings, motion, orbit;} c;
float hash(vec2 v){vec3 p=fract(v.xyx*vec3(.1031,.1030,.0973));p+=dot(p,p.yzx+33.33);return fract((p.x+p.y)*p.z);}
float noise(vec2 p){
    vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);
    return mix(mix(hash(i),hash(i+vec2(1,0)),f.x),mix(hash(i+vec2(0,1)),hash(i+1.),f.x),f.y);
}
void main(){
    vec3 v=normalize(vec3(mix(c.limits.x,c.limits.y,uv.x),mix(c.limits.z,c.limits.w,uv.y),-1.));
    vec3 q=c.rotation.xyz;
    vec3 d=v+2.*cross(q,cross(q,v)+c.rotation.w*v);
    vec2 sky=vec2(atan(d.x,-d.z),asin(d.y));
    vec3 col=mix(vec3(.018,.025,.09),vec3(.075,.14,.26),smoothstep(-.35,.5,-d.y));
    float dust=noise(sky*4.)+.5*noise(sky*10.)+.2*noise(sky*37.);
    col+=vec3(.11,.12,.28)*exp(-abs(d.y-.27*d.x-.09)*6.)*dust;
    for(int i=0;i<3;i++){
        vec2 p=sky*(24.+34.*i)+float(i)*13.;
        vec2 cell=floor(p);
        float r=hash(cell);
        vec2 delta=fract(p)-.2-.6*vec2(hash(cell+11.),hash(cell+4.));
        float star=1.-smoothstep(0.,.048+.039*i,length(delta));
        col+=vec3(.85,.94,1.)*step(.913,r)*star/(1.+.65*i);
    }
    // 远处行星的弧形大气层，天空只随头部转动。
    float h=dot(d,normalize(vec3(.18,-1.,-.16)))-.51;
    float haze=exp(-abs(h)*25.);
    col+=vec3(.16,.46,.81)*haze+vec3(.066,.16,.32)*exp(-abs(h)*6.);
    if(h>0.){
        float clouds=noise(vec2(sky.x*10.,h*70.))+noise(vec2(sky.x*27.,h*135.))*.5;
        col=mix(vec3(.025,.065,.15),vec3(.15,.45,.77)+clouds*vec3(.2,.23,.2),exp(-h*10.));
    }
    col+=vec3(.6,.79,.9)*exp(-abs(h)*180.);
    color=vec4(c.settings.y>.5?pow(col,vec3(2.2)):col,1.);
}
