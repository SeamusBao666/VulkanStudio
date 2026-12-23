#version 450
// Two Vulkan controls for the flight model. The system renders the ship.
struct Knob { vec2 center, goal; float radius, pressed; };
layout(push_constant) uniform Push {
    float width, height, time;
    int srgbTarget;
    Knob knobs[2];
} pc;
layout(location=0) out vec4 color;

// Each column encodes seven pixels, top first. Labels read YAW and PITCH.
const int glyphs[48] = int[](
    3,4,120,4,3,0, 126,9,9,9,126,0, 63,64,56,64,63,0,
    127,9,9,9,6,0, 65,65,127,65,65,0, 1,1,127,1,1,0,
    62,65,65,65,34,0, 127,8,8,8,127,0
);
float ink(float distance) { return 1. - smoothstep(-.75,.75,distance); }
void main() {
    vec2 size = vec2(pc.width,pc.height), uv = gl_FragCoord.xy/size;
    float u = min(size.x,size.y);
    int row = uv.y < .5 ? 0 : 1;
    float y = uv.y - float(row)*.5;
    Knob knob = pc.knobs[row];
    vec3 tint = row==0 ? vec3(.16,.88,1.) : vec3(1.,.58,.18);
    vec3 rgb = vec3(.022,.046,.092);
    vec2 box = (abs(vec2(uv.x-.5,y-.25)) - vec2(.46,.206))*size + .04*u;
    float edge = length(max(box,0.)) + min(max(box.x,box.y),0.) - .04*u;
    rgb += ink(edge) * (vec3(.04,.06,.09) + .065*tint*(1.-uv.x));
    rgb += .20*tint*ink(abs(edge)-.65);
    vec2 p = vec2(uv.x-.10,y-.115)*size;
    float pixel = max(1.,floor(u*.011));
    ivec2 cell = ivec2(floor(p/pixel));
    if(cell.x>=0 && cell.x<(row==0?18:30) && cell.y>=0 && cell.y<7)
        if(((glyphs[cell.x+row*18]>>cell.y)&1)==1) rgb = tint;
    vec2 track = vec2((uv.x-clamp(uv.x,.10,.90))*size.x,(y-.29)*size.y);
    float fill = ink(length(track)-.008*u);
    float x = (uv.x-knob.center.x)*size.x;
    rgb = mix(rgb,x<0.?tint*.77:vec3(.20,.27,.36),fill);
    float tick = abs(fract((uv.x-.1)*25.+.5)-.5)*size.x/25.;
    if(uv.x>=.099 && uv.x<=.901)
        rgb += .39*tint*ink(tick-.0015*u)*ink(abs((y-.37)*size.y)-.011*u);
    float d = length(vec2(x,track.y));
    rgb += tint*.32*exp(-d/(.06*u));
    rgb = mix(rgb,tint,ink(d-(.049+.008*knob.pressed)*u));
    rgb = mix(rgb,vec3(.05,.12,.2),ink(d-.033*u));
    rgb = mix(rgb,vec3(1.),ink(d-.017*u));
    color=vec4(pc.srgbTarget!=0?pow(rgb,vec3(2.2)):rgb,1.);
}
