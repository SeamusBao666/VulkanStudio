#version 450
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec3 color;
layout(location=0) out vec3 N;
layout(location=1) out vec3 tint;
layout(location=2) flat out int layer;
layout(push_constant) uniform View {
    float yaw,pitch,width,height,button,time;
    int srgb,pressed,status;
} v;

void main(){
    layer=gl_InstanceIndex;
    tint=color;
    N=normal;
    if(layer!=0){
        vec2 corner=vec2(gl_VertexIndex==1?3:-1,gl_VertexIndex==2?3:-1);
        gl_Position=vec4(corner,layer==1?.99:.01,1);
        return;
    }
    float c=cos(v.yaw),s=sin(v.yaw),a=cos(v.pitch),b=sin(v.pitch);
    mat3 turn=mat3(1,0,0, 0,a,b, 0,-b,a)*mat3(c,0,-s, 0,1,0, s,0,c);
    vec3 p=turn*position;
    N=turn*normal;
    float room=v.height-1.5*v.button;
    float scale=min(.401*v.width,.314*room);
    float w=1.-.103*p.z;
    vec2 center=vec2(0.,-1.45*v.button/v.height+.013*sin(1.45*v.time));
    vec2 xy=p.xy*vec2(1,-1)*scale*2./vec2(v.width,v.height);
    gl_Position=vec4(xy+center*w,.5-.22*p.z,w);
}
