import type { PercentCrop } from "react-image-crop";
import type { PixelCrop } from "@/app/api/ugc-review";

export const wholeImage: PercentCrop = {unit:"%",x:0,y:0,width:100,height:100};
export type Dimensions = {width:number;height:number};

export function rotatedDimensions(width: number, height: number, rotation: number): Dimensions {
    return rotation===90 || rotation===270 ? {width:height,height:width} : {width,height};
}

export function toPixels(crop: PercentCrop, size: Dimensions): PixelCrop {
    // 우측·하단을 별도로 반올림해 화면 크기와 무관하게 서버 경계 안의 좌표를 만든다.
    const x=Math.max(0,Math.min(size.width-1,Math.round(crop.x*size.width/100)));
    const y=Math.max(0,Math.min(size.height-1,Math.round(crop.y*size.height/100)));
    const right=Math.min(size.width,Math.round((crop.x+crop.width)*size.width/100));
    const bottom=Math.min(size.height,Math.round((crop.y+crop.height)*size.height/100));
    return {x,y,width:Math.max(1,right-x),height:Math.max(1,bottom-y)};
}

export function fromPixels(crop: PixelCrop, size: Dimensions): PercentCrop {
    const x=Math.min(size.width-1,Math.max(0,crop.x)), y=Math.min(size.height-1,Math.max(0,crop.y));
    return {unit:"%",x:x*100/size.width,y:y*100/size.height,
        width:Math.max(1,Math.min(size.width-x,crop.width))*100/size.width,
        height:Math.max(1,Math.min(size.height-y,crop.height))*100/size.height};
}
