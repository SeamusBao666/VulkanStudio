#version 450
layout(location=0) in vec3 N;
layout(location=1) in vec3 tint;
layout(location=2) flat in int layer;
layout(location=0) out vec4 pixel;
layout(push_constant) uniform View {
    float yaw,pitch,width,height,button,time;
    int srgb,pressed,status;
} v;

float segment(vec2 p,vec2 a,vec2 b){
    vec2 d=b-a;
    return length(p-a-d*clamp(dot(p-a,d)/dot(d,d),0.,1.));
}
float clouds(vec2 p){
    float d=min(length(p)-.045,length(p-vec2(.068,-.037))-.071);
    d=min(d,length(p-vec2(.145,-.011))-.055);
    return max(d,p.y-.02);
}
vec3 sky(vec2 uv){
    vec2 p=(uv-.5)*vec2(v.width/v.height,1.);
    vec3 col=mix(vec3(.09,.27,.49),vec3(.39,.76,.87),smoothstep(-.2,.62,uv.y));
    col=mix(col,vec3(1.,.808,.63),smoothstep(.48,.87,uv.y));
    vec2 sun=p-vec2(.31*v.width/v.height,-.224);
    col+=vec3(.5,.31,.16)*exp(-6.*length(sun));
    col=mix(col,vec3(1.,.969,.798),1.-smoothstep(.073,.076,length(sun)));
    vec2 q=p+vec2(.012*v.time,0.);
    q.x=mod(q.x+.5,1.5)-.5;
    float d=min(clouds(q-vec2(-.4,-.105)),clouds((q-vec2(.245,.055))*.72));
    col=mix(col,vec3(1.,.955,.89),.52*(1.-smoothstep(.0,.004,d)));
    for(int i=0;i<3;i++){
        float k=float(i);
        float x=p.x*(2.8+k)+k*1.77;
        float ridge=.24+.076*k+.045*sin(x*2.)+.055*sin(x*5.)+.021*cos(12.*x);
        col=mix(col,mix(vec3(.378,.525,.628),vec3(.057,.14,.253),k*.46),
                smoothstep(ridge-.001,ridge+.001,p.y));
    }
    return col;
}
// 按钮文字用 5×7 点阵绘制，箭头和按下反馈都由工程生成。
const int glyph[7*7]=int[](
    14,17,16,23,17,17,14, 16,16,16,16,16,16,31, 30,17,17,30,17,17,30,
    0,15,17,17,15,1,14, 8,8,8,8,8,8,6, 31,4,4,4,4,4,4, 31,16,16,30,16,16,16
);
bool label(vec2 p,bool left){
    vec2 q=p/.046+vec2(left?8.5:11.5,3.5);
    if(q.x<0.||q.y<0.||q.y>=7.||q.x>=(left?17.:23.))return false;
    int x=int(q.x),id=x/6+(left?0:3);
    return x%6<5 && (glyph[id*7+int(q.y)] & (16>>(x%6)))!=0;
}
vec3 controls(vec2 p){
    bool left=p.x<0.;
    p.x+=left?1.47:-1.47;
    vec2 box=abs(p)-vec2(1.08,.24);
    float edge=length(max(box,vec2(0)))+min(max(box.x,box.y),0.)-.26;
    if(edge>0.)discard;
    vec3 base=left?vec3(.53,.965,.847):vec3(.07,.16,.267);
    if(v.pressed==(left?1:2))base*=.72;
    vec3 ink=left?vec3(.027,.16,.19):vec3(.97,.985,1.);
    vec2 a=p+vec2(.625,0);
    a.x=abs(a.x);
    float mark=min(segment(a,vec2(0,-.195),vec2(0,.069)),segment(a,vec2(0,.07),vec2(.13,-.06)));
    mark=min(mark,segment(a,vec2(.168,.163),vec2(-.03,.163)));
    if(v.status==1)mark=abs(length(a)-.147);
    if(v.status==2)ink=left?vec3(.028,.35,.21):vec3(.53,.965,.847);
    if(v.status==3)ink=left?vec3(.60,.06,.025):vec3(1.,.5,.38);
    if(label(p-vec2(.27,0),left)||mark<.031)return ink;
    return mix(base,ink,.34*smoothstep(-.025,0.,edge));
}
void main(){
    vec2 uv=gl_FragCoord.xy/vec2(v.width,v.height);
    vec3 c;
    if(layer==1)c=sky(uv);
    else if(layer==2)c=controls((gl_FragCoord.xy-vec2(.5*v.width,v.height-.8*v.button))/v.button);
    else{
        vec3 n=normalize(N);
        float key=max(0.,dot(n,normalize(vec3(.85,.93,.54))));
        float rim=pow(1.-abs(n.z),3.);
        vec3 rgb=tint*(vec3(.36,.4,.47)+key*vec3(.95,.84,.68));
        rgb+=rim*vec3(.095,.071,.052)+max(0.,-n.y)*vec3(.055,.026,.016);
        c=pow(rgb,vec3(1./2.2));
    }
    c=clamp(c,0.,1.);
    pixel=vec4(v.srgb!=0?pow(c,vec3(2.2)):c,1.);
}
