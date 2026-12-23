#version 450
layout(location=0) in vec2 ray;
layout(location=1) flat in vec3 basis;
layout(location=2) flat in vec3 tip;
layout(location=3) flat in vec4 ink;
layout(location=0) out vec4 color;
void main(){
    vec2 delta=tip.xy-basis.xy;
    float t=clamp(dot(ray-basis.xy,delta)/max(dot(delta,delta),1e-10),0.,1.);
    vec3 p=mix(basis,tip,t);
    vec2 xy=(ray-p.xy)/p.z;
    float d=length(xy);
    float aa=clamp(fwidth(d),.025,.32);
    float shape=1.-smoothstep(1.-aa,1.+aa,d);
    float z=sqrt(max(0.,1.-d*d));
    vec3 rgb=ink.rgb*(.50+.45*z)+vec3(.14*z);
    if(ink.w>.5){
        float glint=exp(-9.*dot(xy-vec2(-.25,.35),xy-vec2(-.25,.35)));
        rgb=mix(ink.rgb,vec3(1.),.23*z+.57*glint+.28*smoothstep(.68,1.,d));
    }
    color=vec4(rgb,shape*mix(.82,1.,ink.w)+.16*exp(-6.*abs(d-1.)));
}
