/** One complete texture; costume/body artwork is never reassembled. */
export const SQUIRREL_MOTION_SHADER = `
uniform shader artwork;
uniform float2 canvas;
uniform float4 leftEye;
uniform float4 rightEye;
uniform float2 creamSample;
uniform float2 pivot;
uniform float headBottom;
uniform float2 tail[24];
uniform float2 tailLast;
uniform int tailCount;
uniform float4 pose;
uniform float2 tailOffset;
uniform float3 reaction;

float tailDistance(float2 p) {
  bool inside = false;
  float distanceToEdge = 1000.0;
  float2 a = tailLast;
  for (int i = 0; i < 24; i++) {
    if (i < tailCount) {
      float2 b = tail[i];
      if ((a.y > p.y) != (b.y > p.y)) {
        float x = (b.x-a.x)*(p.y-a.y)/(b.y-a.y)+a.x;
        if (p.x < x) inside = !inside;
      }
      float2 edge = b-a;
      float u = clamp(dot(p-a,edge)/max(dot(edge,edge),0.001),0.0,1.0);
      distanceToEdge = min(distanceToEdge,length(p-(a+edge*u)));
      a = b;
    }
  }
  return inside ? distanceToEdge : -distanceToEdge;
}

half4 eyeLid(half4 original, float2 p, float4 eye) {
  float blink = pose.z;
  float2 d = p-eye.xy;
  if (blink < 0.001 || abs(d.x) > eye.z+6.0 || abs(d.y) > eye.w+6.0) return original;
  float mask = (1.0-smoothstep(0.88,1.0,length(d/(eye.zw+float2(6.0))))) * smoothstep(0.0,0.012,blink);
  float2 mapped = float2(d.x,(d.y-blink*6.0)/(1.0-blink*0.96));
  float pupilMask = 1.0-smoothstep(0.96,1.06,length(mapped/(eye.zw+float2(2.0))));
  half4 cream = artwork.eval(creamSample);
  half4 pupil = artwork.eval(eye.xy+mapped);
  half4 painted = mix(cream,pupil,pupilMask*(1.0-smoothstep(0.68,0.95,blink)));
  float nx = d.x/eye.z;
  float curve = mix(7.0+3.2*(1.0-nx*nx), 1.0-8.0*(1.0-nx*nx), pose.w);
  float thickness = 2.2+pose.w*1.0+0.6*(1.0-clamp(nx*nx,0.0,1.0));
  float line = (1.0-smoothstep(thickness-0.55,thickness+0.55,abs(d.y-curve)))
    * (1.0-smoothstep(0.80,1.04,abs(nx))) * smoothstep(0.62,0.96,blink);
  half4 ink = artwork.eval(leftEye.xy+float2(0.0,9.0));
  painted = mix(painted,ink,line);
  return mix(original,painted,mask);
}

half4 main(float2 xy) {
  float2 p = xy/canvas*512.0;
  if (pose.x == 0.0 && pose.y == 0.0 && pose.z == 0.0 && tailOffset.x == 0.0 && tailOffset.y == 0.0) return artwork.eval(p);
  float groundLock = 1.0-smoothstep(400.0,478.0,p.y);
  float distanceToTail = tailDistance(p);
  float tailMask = smoothstep(-8.0,8.0,distanceToTail);
  float flex = pow(1.0-smoothstep(75.0,478.0,p.y),1.35);
  float2 q = p-tailOffset*tailMask*flex*groundLock;
  // Head sampling must not pull the neighboring tail outline into the nod.
  float tailGuard = smoothstep(-85.0,-20.0,distanceToTail);
  float head = (1.0-tailGuard)*(1.0-smoothstep(headBottom-14.0,headBottom+43.0,p.y))*groundLock;
  float angle = (0.065*pose.y+reaction.x)*head;
  float2 delta = q-pivot-float2(0.0,(4.2*pose.y+reaction.y)*head);
  q = pivot+float2(cos(angle)*delta.x-sin(angle)*delta.y,sin(angle)*delta.x+cos(angle)*delta.y);
  float body = (1.0-tailMask)*groundLock;
  float shoulders = smoothstep(headBottom-20.0,headBottom+20.0,p.y)*(1.0-smoothstep(405.0,478.0,p.y));
  q.y += reaction.z*body*shoulders;
  q.x = 190.0+(q.x-190.0)/(1.0+pose.x*0.011*body);
  q.y += 3.5*pose.x*body;
  half4 color = artwork.eval(q);
  color = eyeLid(color,q,leftEye);
  return eyeLid(color,q,rightEye);
}
`;
