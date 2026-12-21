#version 450
layout(location=0) in vec3 n;
layout(location=1) in vec3 dye;
layout(location=2) in vec3 viewDir;
layout(location=0) out vec4 color;
layout(push_constant) uniform Camera {vec4 eye, rotation, limits, settings, motion, orbit;} c;
void main(){
    vec3 N=normalize(n),V=normalize(viewDir);
    if(dot(N,V)<0.)N=-N;
    vec3 sun=normalize(vec3(-.55,.85,.4));
    float light=max(dot(N,sun),0.);
    float rim=pow(1.-clamp(dot(N,V),0.,1.),3.);
    float spec=pow(max(dot(N,normalize(sun+V)),0.),40.);
    vec3 col=dye*(vec3(.23,.29,.44)+light*vec3(1.1,1.,.83));
    col+=vec3(.25,.64,1.)*rim*.67+vec3(1.,.94,.87)*spec*.5;
    col+=vec3(.08,.30,.74)*pow(max(dot(N,normalize(vec3(.5,.2,-1.))),0.),4.);
    if(dye.b>.95 && dye.g>.6 && dye.r<.55)col+=vec3(.03,.8,1.35);
    color=vec4(c.settings.y>.5?col:pow(col,vec3(1./2.2)),1.);
}
