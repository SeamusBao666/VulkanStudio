#version 450
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 origin;
layout(location=4) in vec4 axisX;
layout(location=5) in vec4 axisY;
layout(location=6) in vec4 axisZ;

layout(location=0) out vec2 texCoord;
layout(location=1) out vec3 worldNormal;
layout(location=2) out vec3 toEye;
layout(location=3) flat out vec4 material;

layout(push_constant) uniform Camera {
    vec4 lens;
    vec4 fx;
    vec4 jitter;
} camera;

void main(){
    int kind=int(origin.w+0.5);
    material=vec4(origin.w,axisX.w,axisY.w,axisZ.w);
    texCoord=uv;
    worldNormal=vec3(0,0,1);
    toEye=vec3(0,0,1);
    if(kind==0){
        texCoord=position.xy;
        gl_Position=vec4(position.xy,0.99999,1.0);
        return;
    }
    vec3 local=position;
    vec3 n=normal;
    float phase=axisY.w;
    if(kind==2){
        // 球面扰动产生连续的卷云轮廓，避免出现规则的球体阵列。
        float t=camera.lens.w;
        vec3 q=position*3.6+vec3(phase,phase*1.7,phase*2.3);
        float wave=sin(q.x+t*1.8)*sin(q.y-t*1.3)*cos(q.z+t*1.5);
        float wave2=sin(5.0*position.y+phase+t)*cos(4.0*position.z+phase);
        local*=1.0+0.063*wave+0.036*wave2;
        n=normalize(normal+0.076*vec3(cos(q.x),sin(q.z),cos(q.y)));
    }else if(kind==4){
        float a=uv.x*6.28318530718;
        float width=axisX.w*(0.78+0.22*sin(5.0*a+phase));
        local.xy*=1.0+width*uv.y;
    }
    mat3 model=mat3(axisX.xyz,axisY.xyz,axisZ.xyz);
    vec3 p=origin.xyz+model*local;
    // 正交局部坐标轴上的逆转置法线变换，支持非均匀缩放。
    vec3 inverseScale=1.0/max(vec3(dot(axisX.xyz,axisX.xyz),dot(axisY.xyz,axisY.xyz),dot(axisZ.xyz,axisZ.xyz)),vec3(0.0000001));
    worldNormal=normalize(model*(n*inverseScale));
    toEye=vec3(0.0,0.0,9.5)-p;
    float w=toEye.z;
    float z=(w-0.35)*(24.0/23.65);
    vec2 xy=p.xy*vec2(camera.lens.x,-camera.lens.y);
    xy+=camera.jitter.xy*w;
    gl_Position=vec4(xy,z,w);
}
