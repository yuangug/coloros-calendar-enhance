/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Adapted from ItosEO/COUI-Kit @ 184aa40dc562a3d8689ebb442186b17452b9705c
 * CouiMenuBlur.kt, CouiMaterial.kt, CouiEdge.kt and CouiContour.kt.
 * Panels and timetable cards provide their own contour uniforms and lower corners.
 */
package com.lcodexs.coursealarm;

final class CouiKitShaders {
    private CouiKitShaders() {}

    static final String DOWNSAMPLE = """
            uniform shader child;
            uniform float2 inputSize;
            half offset = 0.25;

            half4 sampleChild(float2 xy) {
                return child.eval(clamp(xy * 4.0, float2(0.5), inputSize - 0.5));
            }

            half4 main(float2 xy) {
                half4 c = sampleChild(xy + float2(+offset, +offset));
                    c += sampleChild(xy + float2(+offset, -offset));
                    c += sampleChild(xy + float2(-offset, -offset));
                    c += sampleChild(xy + float2(-offset, +offset));
                return half4(c.rgb * 0.25, 1.0);
            }
            """;

    static final String KAWASE = """
            uniform shader child;
            uniform float2 inputSize;
            uniform float in_blurOffset;

            half4 sampleChild(float2 xy) {
                return child.eval(clamp(xy, float2(0.5), inputSize - 0.5));
            }

            half4 main(float2 xy) {
                half4 c = sampleChild(xy);
                c += sampleChild(xy + float2(+in_blurOffset, +in_blurOffset));
                c += sampleChild(xy + float2(+in_blurOffset, -in_blurOffset));
                c += sampleChild(xy + float2(-in_blurOffset, -in_blurOffset));
                c += sampleChild(xy + float2(-in_blurOffset, +in_blurOffset));
                return half4(c.rgb * 0.2, 1.0);
            }
            """;

    static final String MATERIAL = """
            float lum(float3 color) {
                return dot(color, float3(0.3, 0.59, 0.11));
            }

            float3 luminosity(float3 source, float3 destination) {
                float destinationLum = lum(destination);
                float sourceLum = lum(source);
                float3 color = destination + (sourceLum - destinationLum);
                float minColor = min(min(color.x, color.y), color.z);
                float maxColor = max(max(color.x, color.y), color.z);
                if (minColor < 0.0) {
                    return sourceLum + ((color - sourceLum) * sourceLum) / (sourceLum - minColor);
                } else if (maxColor > 1.0) {
                    return sourceLum + ((color - sourceLum) * (1.0 - sourceLum)) / (maxColor - sourceLum);
                }
                return color;
            }

            float overlay(float source, float destination) {
                return destination < 0.5
                    ? 2.0 * source * destination
                    : 1.0 - 2.0 * (1.0 - source) * (1.0 - destination);
            }

            float3 overlay(float3 source, float3 destination) {
                return float3(
                    overlay(source.x, destination.x),
                    overlay(source.y, destination.y),
                    overlay(source.z, destination.z)
                );
            }

            half4 couiMaterial(half4 inColor, float4 mixColor, float4 blendColor) {
                float3 luminosityColor = luminosity(mixColor.rgb, inColor.rgb);
                inColor.rgb = mix(inColor.rgb, luminosityColor, mixColor.a);
                float3 overlayColor = overlay(blendColor.rgb, inColor.rgb);
                inColor.rgb = mix(inColor.rgb, overlayColor, blendColor.a);
                return inColor;
            }

            uniform shader content;
            uniform float4 uMixColor;
            uniform float4 uBlendColor;
            uniform float uColorDodge;

            half4 main(float2 coordinate) {
                half4 color = content.eval(coordinate);
                if (uColorDodge < 0.5) return couiMaterial(color, uMixColor, uBlendColor);
                color.rgb = mix(color.rgb, luminosity(uMixColor.rgb, color.rgb), uMixColor.a);
                // MaterialFilter::appendColorDodge：不提前限幅；在最终 SDR 输出处合成。
                color.rgb = mix(color.rgb, color.rgb / (1.0 - uBlendColor.rgb), uBlendColor.a);
                return color;
            }
            """;

    static final String CONTOUR = """
            uniform float u_commonArray[8];
            uniform float u_shadowArray[16];
            uniform float u_edgeArray[16];

            const float EPS = 1e-6;
            const float EFFECT_PARAM_THRESHOLD = 0.001;

            struct CommonDataRect{
                float2 halfResolution;
                float2 pos;
                float2 halfSize;
                float coner;
                float weight;
            };

            float random(float2 p){
                return fract(sin(dot(p.yx,float2(79.1214,78.233)))*43760.5453);
            }

            float softLight(float A,float B){
                float l=B-(1.-2.*A)*B*(1.-B);
                float h=B+(2.*A-1.)*(sqrt(B)-B);
                return mix(l,h,step(.5,A));
            }

            float powFast(float x, float n) {
                // 保护极小值，防止 log2(0)
                x = max(x, 1e-8);
                return exp2(log2(x) * n);
            }

            float lpNorm(float2 v, float n) {
                v = abs(v);
                float m = max(v.x, v.y);
                if (m < 1e-8) return 0.0;
                float2 u = v / m;
                float s = powFast(u.x, n) + powFast(u.y, n);
                return m * exp2(log2(max(s, EPS)) / n);
            }

            float lpNorm4(float2 v) {
                v = abs(v);
                float2 v2 = v * v;
                float2 v4 = v2 * v2;
                return sqrt(sqrt(max(v4.x + v4.y, 0.0)));
            }

            float sdRoundRect(float2 p, float2 halfSize, float r, float n) {
                float2 q = abs(p) - halfSize + float2(r);
                float nClamped = max(n, 2.0);
                float dCorner = (abs(nClamped - 4.0) < 1e-3) ? lpNorm4(max(q, 0.0)) : lpNorm(max(q, 0.0), nClamped);
                if (q.x > 0.0 && q.y > 0.0) return dCorner - r;
                else return max(q.x, q.y) - r;
            }

            // ShadowEdge NEW_G2：直边到圆角区的 AA 宽度，不改既有菜单/FAB 的裁剪契约。
            float shadowEdgeCoverage(CommonDataRect rectData, float d) {
                float2 q = abs(rectData.pos) - rectData.halfSize + float2(rectData.coner);
                float zone = min(q.x, q.y);
                float transitionPixels = 4.0;
                float factor = smoothstep(-transitionPixels - 2.0, -transitionPixels * 0.2, zone);
                float aa = mix(EPS, 1.0, factor);
                return 1.0 - smoothstep(-aa, aa, d);
            }

            float4 blendMenuInnerGlow(CommonDataRect rectData, float4 color, float d, float2 fragCoord) {
                float3 uFadeColor = float3(u_shadowArray[0], u_shadowArray[1], u_shadowArray[2]);
                float3 uFadeAlpha = float3(u_shadowArray[3], u_shadowArray[4], u_shadowArray[5]);
                float uFadeIn = u_shadowArray[6];
                float2 uFadeOffset = float2(u_shadowArray[7], u_shadowArray[8]);
                float2 uFadeScale = float2(u_shadowArray[9], u_shadowArray[10]);
                float uFadeInPara1 =  u_shadowArray[11];
                float uFadeInPara2 =  u_shadowArray[12];
                float uFadeOut = u_shadowArray[13];
                float uFadeOutPara1 =  u_shadowArray[14];
                float uFadeOutPara2 = u_shadowArray[15];
                float preCalcMinC = min(rectData.halfSize.x,rectData.halfSize.y);
                float2 fadeConer;
                fadeConer.y = min(preCalcMinC, max(uFadeOut*1.2, rectData.coner));

                float fadeAlpha = 0.0;
                if(any(greaterThan(uFadeAlpha.xy, float2(EFFECT_PARAM_THRESHOLD)))) {
                    float2 pos_new = (rectData.pos-uFadeOffset);
                    float fadeLine = uFadeIn*-1.0;
                    float fadeSdf = fadeLine;
                    float2 halfSizeFade = rectData.halfSize*uFadeScale;
                    fadeConer.x = min(min(halfSizeFade.x, halfSizeFade.y),max(uFadeIn*1.2,rectData.coner));
                    if(any(greaterThan(abs(pos_new), halfSizeFade - float2(fadeConer.x)))) {
                        fadeSdf = sdRoundRect(pos_new, halfSizeFade, fadeConer.x, rectData.weight);
                        float alpha = smoothstep(fadeLine,0.0,fadeSdf);
                        if(uFadeInPara2>EFFECT_PARAM_THRESHOLD) {
                            alpha = pow(alpha, uFadeInPara1)*uFadeInPara2+(1.0-uFadeInPara2)*alpha;
                        }
                        alpha = alpha*(uFadeAlpha.x-uFadeAlpha.y) + uFadeAlpha.y;
                        fadeAlpha = alpha;
                    } else {
                        fadeAlpha = uFadeAlpha.y;
                    }
                }

                if(uFadeAlpha.z>EFFECT_PARAM_THRESHOLD) {
                    float fadeLine =  uFadeOut *-1.0;
                    float fadeSdf = fadeLine;
                    if(any(greaterThan(abs(rectData.pos), rectData.halfSize - float2(fadeConer.y)))) {
                        if(abs(fadeConer.y - rectData.coner) < EFFECT_PARAM_THRESHOLD) {
                            fadeSdf = d;
                        } else {
                            fadeSdf = sdRoundRect(rectData.pos, rectData.halfSize, fadeConer.y, rectData.weight);
                        }
                        float alpha = smoothstep(fadeLine,0.0,fadeSdf);
                        if(uFadeOutPara2>EFFECT_PARAM_THRESHOLD) {
                            alpha = pow(alpha, uFadeOutPara1)*uFadeOutPara2+(1.0-uFadeOutPara2)*alpha;
                        }
                        alpha *= uFadeAlpha.z;
                        fadeAlpha = mix(fadeAlpha, 1.0,alpha);
                    }
                }

                float2 uv_pos=fragCoord.xy*0.013;
                float n=clamp((random(uv_pos)-.5)*0.01+.5,0.,1.);
                fadeAlpha=clamp(softLight(n,fadeAlpha),0.0,1.0);
                float4 fadeColor = float4(uFadeColor, fadeAlpha);
                fadeColor.rgb *= fadeColor.a;
                float4 reColor = float4(0.0);
                reColor.rgb = color.rgb*(1.0-fadeColor.a)+fadeColor.rgb;
                reColor.a = color.a*(1.0-fadeColor.a)+fadeColor.a;
                return reColor;
            }

            float getDis(float2 pos,float2 halfsize) {
                float2 rect=abs(pos-halfsize);
                return rect.x+rect.y;
            }

            half4 blendEdge(CommonDataRect rectData, half4 color, float d) {
                float3 uRectLineColor = float3(u_edgeArray[0], u_edgeArray[1], u_edgeArray[2]);
                float2 uRectLineNear = float2(u_edgeArray[3], u_edgeArray[4]);
                float2 uRectLineFar = float2(u_edgeArray[5], u_edgeArray[6]);
                float2 uRectLineAlpha = float2(u_edgeArray[7], u_edgeArray[8]);
                half4 uRectLineFade = half4(u_edgeArray[9], u_edgeArray[10], u_edgeArray[11], u_edgeArray[12]);
                float uAngle = u_edgeArray[13];
                float uRectLinePara1 = u_edgeArray[14];
                float uRectLinePara2 = u_edgeArray[15];
                float2 rectLineNear=uRectLineNear;
                float2 rectLineFar=uRectLineFar;
                half4 rectLineFade=uRectLineFade;
                if(d<-max(rectLineNear.y,rectLineFar.y)) {
                    return color;
                }
                float distanceAll = (rectData.halfSize.x+rectData.halfSize.y)*2.0;
                float2 halfSize = rectData.halfSize;
                float ratio = mod(uAngle+rectData.halfSize.x/distanceAll*0.5+0.5,1.0);
                float2 dir_pos= normalize(rectData.pos);
                float2 dirAbs_pos = abs(dir_pos);
                float2 pos_n = min(float2(dirAbs_pos.xy*halfSize.yx/max(float2(.001),dirAbs_pos.yx)),halfSize)*sign(dir_pos);
                float2 halfSize_symobol = float2(-halfSize.y,halfSize.x);
                float flag = mix(-1.0,1.0, step(ratio,0.5))*dot(halfSize_symobol,pos_n);
                float dis_point = distanceAll*min(ratio,1.0-ratio)*2.0;
                float dis_pos = getDis(pos_n,halfSize);
                float distance_near = mix(dis_point+dis_pos,abs(dis_point-dis_pos),step(0.,flag));
                distance_near=min(2.*distanceAll-distance_near,distance_near);
                float lineNearAlpha = uRectLineAlpha.x*smoothstep(rectLineFade.y*distanceAll, rectLineFade.x*distanceAll, distance_near);
                float lineFarAlpha = uRectLineAlpha.y*smoothstep(rectLineFade.w*distanceAll, rectLineFade.z*distanceAll, distanceAll-distance_near);

                float lineNearSdf=smoothstep(-rectLineNear.y,-rectLineNear.x,d);
                float lineFarSdf=smoothstep(-rectLineFar.y,-rectLineFar.x,d);

                if(uRectLinePara2 > EPS) {
                    lineNearSdf = pow(lineNearSdf, uRectLinePara1)*uRectLinePara2+(1.0-uRectLinePara2)*lineNearSdf;
                    lineFarSdf = pow(lineFarSdf, uRectLinePara1)*uRectLinePara2+(1.0-uRectLinePara2)*lineFarSdf;
                }

                lineNearAlpha*=lineNearSdf;
                lineFarAlpha*=lineFarSdf;

                float lineAlpha = clamp(lineNearAlpha+lineFarAlpha,0.,1.);
                half4 edge = half4(uRectLineColor * lineAlpha, lineAlpha);
                return color * (1.0 - lineAlpha) + edge;
            }

            uniform float bottomRadius;

            half4 main(float2 fragCoord) {
                float2 coords = float2(fragCoord.x, u_commonArray[1]*2.0-fragCoord.y);
                CommonDataRect rectData;
                rectData.halfResolution = float2(u_commonArray[0], u_commonArray[1]);
                rectData.pos = coords - float2(u_commonArray[2], u_commonArray[3]) - rectData.halfResolution;
                rectData.halfSize = float2(u_commonArray[4], u_commonArray[5]);
                rectData.coner = rectData.pos.y < 0.0 ? bottomRadius : u_commonArray[6];
                rectData.weight = u_commonArray[7];
                float d = sdRoundRect(rectData.pos, rectData.halfSize, rectData.coner, rectData.weight);
                float coverage = shadowEdgeCoverage(rectData, d);
                if (coverage < EFFECT_PARAM_THRESHOLD) return half4(0.0);
                half4 color = half4(blendMenuInnerGlow(rectData, half4(0.0), d, fragCoord));
                if (dot(rectData.pos, rectData.pos) >= EPS) color = blendEdge(rectData, color, d);
                return color * coverage;
            }
            """;
}
