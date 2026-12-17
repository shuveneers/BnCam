#pragma once
#include "PhotographicProfile.h"
#include <opencv2/imgproc.hpp>

namespace bncam::photo {
// Already host-visible BGR output, after both CPU and resident rendering. Only Pop
// needs a spatial reference. Downsample before touching the destination in place.
inline void finish(cv::Mat& image,const Plan& plan,bool cpuYuv=false){
    if(image.empty() || (!plan[10] && !(cpuYuv && plan[13])))return;
    cv::Mat grid;
    if(plan[10]>0.f){
        const int radius=std::max(4,std::min(image.cols,image.rows)/96);
        cv::resize(image,grid,cv::Size(std::max(1,image.cols/radius),std::max(1,image.rows/radius)),0,0,cv::INTER_AREA);
        cv::cvtColor(grid,grid,cv::COLOR_BGR2GRAY);
        cv::GaussianBlur(grid,grid,cv::Size(5,5),1.1);
    }
    cv::parallel_for_(cv::Range(0,image.rows),[&](const cv::Range& range){
        for(int y=range.start;y<range.end;y++){
            auto row=image.ptr<cv::Vec3b>(y);
            for(int x=0;x<image.cols;x++){
                float r=row[x][2]/255.f,g=row[x][1]/255.f,b=row[x][0]/255.f;
                float u=(x+.5f)/image.cols,v=(y+.5f)/image.rows;
                if(!grid.empty()){
                    float xx=std::max(0.f,u*grid.cols-.5f),yy=std::max(0.f,v*grid.rows-.5f);
                    int i=int(xx),j=int(yy),k=std::min(i+1,grid.cols-1);
                    auto a=grid.ptr<unsigned char>(j),d=grid.ptr<unsigned char>(std::min(j+1,grid.rows-1));
                    float base=((a[i]+(a[k]-a[i])*(xx-i))*(1-(yy-j))+(d[i]+(d[k]-d[i])*(xx-i))*(yy-j))/255.f;
                    float l=.299f*r+.587f*g+.114f*b;
                    float diff=l-base;
                    float delta=plan[10]*.58f*diff/(1.f+50.f*diff*diff)*photoGate(l*9.f)*photoGate((1.f-l)*9.f);
                    r+=delta;g+=delta;b+=delta;
                }
                if(cpuYuv)photoApply(plan,r,g,b,2*u-1,2*v-1);
                row[x]=cv::Vec3b(cv::saturate_cast<uchar>(b*255),cv::saturate_cast<uchar>(g*255),cv::saturate_cast<uchar>(r*255));
            }
        }
    });
}
}
