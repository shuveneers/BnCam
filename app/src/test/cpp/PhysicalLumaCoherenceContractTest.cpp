#include "../../main/cpp/PhysicalLumaDenoise.h"
#include <cassert>
#include <cmath>
#include <random>
#include <vector>
#include <iostream>
#include <algorithm>
using namespace bncam::luma;
constexpr int W=64,H=64;
float calc(int pattern,float amplitude,float& mse,float& projection,bool enable,bool addNoise,int seed){
 std::vector<Pixel> in(W*H),clean(W*H),out(W*H);
 std::mt19937 mt(seed);std::normal_distribution<float> noise(0,1);
 float variance=0.000030f;
 for(int y=0;y<H;++y)for(int x=0;x<W;++x){float v=.015f;
 switch(pattern){case 0:break;case 1:v+=amplitude*(x==W/2);break;case 2:v+=amplitude*(x==y);break;case 3:v+=amplitude*(x%2);break;case 4:v+=amplitude*std::sin(.7f*x)*std::sin(.9f*y);break;case 5:v+=amplitude*(x>W/2);break;}
 float q=addNoise?std::sqrt(variance)*noise(mt):0;
 clean[y*W+x]={v,v,v};in[y*W+x]={v+q,v+q,v+q};
 }
 auto read=[&](int x,int y){return in[std::clamp(y,0,H-1)*W+std::clamp(x,0,W-1)];};
 for(int y=0;y<H;++y)for(int x=0;x<W;++x){int i=y*W+x;out[i]=filter(x,y,{variance,1,enable},in[i],read,[](int,int){return 1.f;}).pixel;}
 double xsum=0,ysum=0,xxsum=0,xysum=0,err=0,noiseErr=0;int count=0;float maxChroma=0;
 for(int y=8;y<H-8;++y)for(int x=8;x<W-8;++x){int i=y*W+x;float a=out[i][0],b=clean[i][0],original=in[i][0];
 xsum+=b;ysum+=a;xxsum+=b*b;xysum+=b*a;err+=(a-b)*(a-b);noiseErr+=(original-b)*(original-b);count++;
 maxChroma=std::max(maxChroma,std::abs(out[i][0]-out[i][1]));
 }
 assert(maxChroma<1e-6);mse=float(err/count);
 projection=xxsum-xsum*xsum/count>1e-18 ? float((xysum-xsum*ysum/count)/(xxsum-xsum*xsum/count)):1;
 return float(err/std::max(1e-16,noiseErr));
}
int main(){
 bool ok=true;int cases=0;float maxProjectionLoss=0;
 for(int p=1;p<=5;++p)for(float amp:{.002f,.005f,.012f,.025f,.07f}){
  float a,b,pa,pb;calc(p,amp,a,pa,false,false,14);calc(p,amp,b,pb,true,false,14);
  maxProjectionLoss=std::min(maxProjectionLoss,pb-pa);
  if(pb<pa-0.007f)ok=false;
  cases++;
 }
 float meanDelta=0;
 for(int p=0;p<=5;++p)for(int seed=11;seed<16;++seed){float a,b,pa,pb;calc(p,.018f,a,pa,false,true,seed);calc(p,.018f,b,pb,true,true,seed);if(b>a*1.01f)ok=false;meanDelta+=b/a;cases++;}
 // Legacy mode must be bit-identical when the new authority flag is off.
 {auto read=[](int,int){return Pixel{0.5f,0.4f,0.3f};};
  Pixel p{0.5f,0.4f,0.3f};auto a=filter(4,4,{.00003f,1,false},p,read,[](int,int){return 1.f;});
  assert(a.pixel==p);
  auto b=filter(4,4,{.00003f,1,true},p,read,[](int,int){return 1.f;});
  assert(b.pixel==p);
 }
 std::cout<<"cases="<<cases<<" max_projection_delta="<<maxProjectionLoss<<" mean_noise_mse_ratio="<<meanDelta/30<<" pass="<<ok<<"\n";
 return ok?0:1;
}
