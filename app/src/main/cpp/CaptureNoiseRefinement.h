#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <vector>

namespace bncam::raw {
struct Refinement {
    double prior=0, observedSigma=0, shot=1, read=1, confidence=0;
    int accepted=0, rejected=0;
    const char* status="incompatible_history";
};

inline double median(std::vector<double>& values) {
    auto mid=values.begin()+values.size()/2;
    std::nth_element(values.begin(),mid,values.end());
    return values.size()%2 ? *mid : (*mid+*std::max_element(values.begin(),mid))*.5;
}

// Sample disjoint 12x12 single-plane windows on a stratified sensor grid.
// Quadrant, phase and row/column means screen structure independently of
// the rank of the measured noise. Never select the quietest N windows.
template<class Read>
Refinement refine(int width,int height,int px,int py,double shot,double read,
                  double adcFloor,double trust,Read sample) {
    Refinement result;
    result.status="invalid_prior";
    if(width<512 || height<384 || !(trust>=.25 && trust<=1) ||
       !(adcFloor>0 && shot>=0 && read>=0 && shot+read>0))return result;
    const double offset=std::max(read,adcFloor);
    struct Region { double ratio, share, variance, agreement; };
    std::vector<Region> regions;
    std::array<bool,12> zones{};
    for(int j=0;j<12;j++) for(int i=0;i<16;i++){
        int x0=(((2*i+1)*width/32-12)&~1)+px;
        int y0=(((2*j+1)*height/24-12)&~1)+py;
        double a[12][12],row[12]{},col[12]{},quad[4]{},phase[4]{},mean=0;
        bool valid=true;
        for(int y=0;y<12;y++)for(int x=0;x<12;x++){
            double z=sample(x0+2*x,y0+2*y);
            valid &= z>0 && z<.985;
            a[y][x]=z; row[y]+=z; col[x]+=z; mean+=z;
            quad[2*(y/6)+x/6]+=z; phase[2*(y%2)+x%2]+=z;
        }
        mean/=144;
        double var=shot*mean+offset,sd=std::sqrt(var);
        if(!valid || mean<4*sd || mean+4*sd>.985 || var<2*adcFloor)continue;
        for(int k=0;k<4;k++)
            valid &= std::max(std::abs(quad[k]-36*mean),std::abs(phase[k]-36*mean))<27*sd;
        for(int k=0;k<12;k++)
            valid &= std::max(std::abs(row[k]-12*mean),std::abs(col[k]-12*mean))<17*sd;
        if(!valid)continue;

        // Catch diagonal weave and repeated detail that cancels in row
        // averages. Lag products test correlation, not residual amplitude.
        double energy=0, horizontal=0, vertical=0, diag=0, anti=0;
        for(int y=1;y<11;y++)for(int x=1;x<11;x++){
            double d=a[y][x]-mean;
            energy+=d*d;
            horizontal+=d*(a[y][x+1]-mean);
            vertical+=d*(a[y+1][x]-mean);
            diag+=d*(a[y+1][x+1]-mean);
            anti+=d*(a[y+1][x-1]-mean);
        }
        if(std::max({std::abs(horizontal),std::abs(vertical),
                     std::abs(diag),std::abs(anti)})>.38*energy)continue;

        // Disjoint triples per axis. The second difference annihilates a
        // linear ramp. Its variance is (1 + 4 + 1) times local variance.
        std::array<double,48> h{},v{};
        for(int k=0;k<12;k++)for(int t=0;t<4;t++){
            int u=3*t;
            valid &= std::abs(a[k][u]-mean)<6*sd && std::abs(a[k][u+1]-mean)<6*sd &&
                     std::abs(a[k][u+2]-mean)<6*sd;
            h[4*k+t]=std::abs(a[k][u]-2*a[k][u+1]+a[k][u+2]);
            v[4*k+t]=std::abs(a[u][k]-2*a[u+1][k]+a[u+2][k]);
        }
        if(!valid)continue;
        auto scale=[](auto& d){
            std::nth_element(d.begin(),d.begin()+24,d.end());
            return .5*(d[24]+*std::max_element(d.begin(),d.begin()+24))/(.67448975*std::sqrt(6.));
        };
        double sx=scale(h),sy=scale(v),sigma=.5*(sx+sy);
        if(!(sigma>0) || std::abs(sx-sy)>.72*sigma)continue;
        regions.push_back({sigma*sigma/var,shot*mean/var,var,1-.5*std::abs(sx-sy)/sigma});
        zones[(j/4)*4+i/4]=true;
    }
    int n=result.accepted=int(regions.size());
    result.rejected=192-n;
    result.status="insufficient_coverage";
    if(!n)return result;
    std::vector<double> ratios, deviations;
    double agreement=0;
    for(auto r:regions){
        ratios.push_back(r.ratio);
        result.prior+=r.variance/n;
        agreement+=r.agreement/n;
    }
    double ratio=median(ratios);
    result.observedSigma=std::sqrt(result.prior*ratio);
    int coverage=int(std::count(zones.begin(),zones.end(),true));
    if(n<12 || coverage<4)return result;
    int outliers=0;
    for(double r:ratios){
        deviations.push_back(std::abs(r/ratio-1));
        if(deviations.back()>.75)outliers++;
    }
    double mad=median(deviations);
    result.status="inconsistent_regions";
    if(mad>.48 || ratio<.55 || ratio>2.5)return result;
    std::sort(regions.begin(),regions.end(),[](auto a,auto b){return a.share<b.share;});
    std::vector<double> low,high;
    int m=n/3;
    double l=0,h=0;
    for(int i=0;i<m;i++){
        low.push_back(regions[i].ratio); high.push_back(regions[n-1-i].ratio);
        l+=regions[i].share/m; h+=regions[n-1-i].share/m;
    }
    // Fit in shot-fraction space: ratio = readScale + share*(shotScale-readScale).
    // Only extrapolate the two robust group estimates when well conditioned.
    bool split=m>=12 && h-l>.35;
    double slope=split?(median(high)-median(low))/(h-l):0;
    double intercept=split?median(low)-slope*l:ratio;
    result.confidence=std::min(1.,(n-8)/56.)*std::min(1.,coverage/9.)*
        agreement*(1.-double(outliers)/n)*std::clamp((.48-mad)/.27,0.,1.)*
        (.70+.30*(h-l))*(1.-.4*trust);
    auto blend=[&](double target){
        return 1+result.confidence*std::clamp(target-1.,-.16,split?.75:.55);
    };
    result.shot=blend(intercept+slope);
    result.read=blend(intercept);
    result.status=split?"shot_read":"bounded";
    return result;
}
} // namespace bncam::raw
