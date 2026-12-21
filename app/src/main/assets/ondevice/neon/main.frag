#version 450
layout(push_constant) uniform Neon { vec4 screen,ball,stats; uvec4 bricks; };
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
void main(){
    vec2 s=screen.xy, p=gl_FragCoord.xy, uv=p/s;
    float t=screen.z,h=s.y,u=min(s.x,h);
    vec3 cyan=vec3(.09,.96,.96),white=vec3(.95,.98,1.);
    const vec3 colors[5]=vec3[](vec3(1,.12,.39),vec3(1,.47,.11),vec3(1,.83,.17),
                                vec3(.04,.91,.77),vec3(.51,.34,1));
    vec3 c=vec3(.024,.028,.091)+vec3(.085,.03,.18)*exp(-5.*abs(uv.y-.53));
    vec2 z=p/(.066*u);
    float star=hash(floor(z));
    if(star>.75) c+=white*ink(length(fract(z)-vec2(.25,.64))*.066*u-1.)*(.37+.21*cos(t*3.+star*80.));
    // 透视地板与发光砖。根据像素所属的行列只读取一块砖。
    if(uv.y>.53){
        float d=uv.y-.53;
        vec2 grid=vec2((uv.x-.5)*6.,1.)/(d+.15);
        vec2 lines=abs(fract(grid+.5)-.5)/max(fwidth(grid),vec2(.0001));
        c+=vec3(.13,.055,.29)*exp(-min(lines.x,lines.y))*smoothstep(.0,.12,d);
    }
    ivec2 cell=ivec2(floor((uv-vec2(.5,.199))/vec2(.113,.064)+vec2(4,.5)));
    int i=cell.x+cell.y*8;
    if(all(greaterThanEqual(cell,ivec2(0))) && cell.x<8 && cell.y<5 && (bricks[i/32]&(1u<<uint(i%32)))!=0u){
        vec2 q=(uv-vec2(.5+(float(cell.x)-3.5)*.113,.199+float(cell.y)*.064))*s;
        float d=box(q,s*vec2(.051,.024),.009*u);
        vec3 tint=colors[cell.y];
        c+=tint*.43*exp(-abs(d)/(.01*u));
        c=mix(c,tint*(.83-.22*q.y/(.024*h))+.22*exp(-abs(d+1.5)),ink(d));
        c+=ink(box(q+vec2(0,.015*h),s*vec2(.041,.002),.001*u))*.38;
    }
    c+=cyan*.46*ink(abs(p.y-.125*h)-.001*h);
    for(int j=0;j<3;++j) {
        vec2 q=p-vec2(.055*s.x+.048*u*j,.065*h);
        c+=colors[0]*(stats.z>float(j)?1.:.15)*ink(length(q)-.016*u);
        q=p-vec2(.945*s.x-.037*u*j,.065*h);
        c+=cyan*(.9-.23*j)*ink(box(vec2(q.x+.36*q.y,q.y),u*vec2(.007,.022),.002*u));
    }
    c+=white*digits(p-s*vec2(.5,.065),int(stats.y),4,min(.064*h,.094*u));
    if(stats.z>0. && bricks.z>0u) {
        vec2 q=p-s*ball.xy;
        float r=.016*h;
        if(stats.w>0.) {
            vec2 trail=ball.zw*s*.11;
            float a=clamp(-dot(q,trail)/dot(trail,trail),0.,1.);
            c+=cyan*.57*(1.-a)*exp(-length(q+trail*a)/r);
        } else {
            for(int j=1;j<=8;++j)
                c+=cyan*(.55+.33*sin(t*4.-j))*ink(length(q-ball.zw*s*.049*j)-.004*h);
        }
        c+=cyan*.51*exp(-abs(length(q)-r)/r);
        c=mix(c,white,ink(length(q)-r));
    } else {
        c+=digits(p-s*vec2(.5,.679),int(stats.y),4,.14*u)*(stats.z>0.?cyan:colors[0]);
    }
    vec2 pad=p-s*vec2(stats.x,.893);
    float paddle=box(pad,vec2(.114*s.x,.0125*h),.012*h);
    c+=cyan*.47*exp(-abs(paddle)/(.012*h));
    c=mix(c,cyan+vec3(.73)*smoothstep(-.003*h,.008*h,-pad.y),ink(paddle));
    color=result(c);
}
