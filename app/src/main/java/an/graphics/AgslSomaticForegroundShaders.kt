package an.graphics

/**
 * AGSL-шейдер переднего соматического, дыхательного и ЭМДР-слоя (Pass 2).
 *
 * Рисуется строго поверх мира (`worldNode`) в премультиплицированном `half4(srgb * alpha, alpha)`:
 * 1) Адаптивная под портрет/ландшафт 6/12-лепестковая дыхательная мембрана 0.1 Гц + 12 живых частиц;
 * 2) Кардио-визуальный ореол телесной когерентности у центра и под касающейся ладонью;
 * 3) Периферические панорамные световые крылья вдоль краёв AMOLED-панели (снижение фовеального туннеля);
 * 4) Двусторонняя жемчужная ЭМДР-сфера, 18-точечный акварельный шлейф и бликовая дорожка
 *    отражения сферы на поверхности озера (с искажением от волн касаний);
 * 5) 10 одновременных 3-гребневых капиллярных волн с хроматической дисперсией, перспективой на воде
 *    и тёплым окном соматической агентности под ладонью.
 */
object AgslSomaticForegroundShaders {

    const val TRAIL_CAPACITY: Int = 18
    const val RIPPLE_CAPACITY: Int = 10

    val FOREGROUND_SOMATIC_AGSL: String = $$"""
        uniform float2 uResolution;
        uniform float uTimeSec;

        uniform float3 uHorizonColorLin;
        uniform float3 uAccentOrbColorLin;
        uniform float3 uSunColorLin;
        uniform float uGravityShift;

        uniform float uBreathAperture;
        uniform float uRespWeight;
        uniform float uCardioPulse;
        uniform float uCardioWeight;

        uniform float uPeripheralSpread;
        uniform float uPeripheralAlpha;

        uniform float2 uBilateralPos;
        uniform float uBilateralVis;
        uniform float uBilateralTurnPulse;
        uniform float uSaccadeMix;
        uniform float uWaterReflectionWeight;

        // x = [-1..1] позиция, y = вертикальный сдвиг дуги, z = alpha энергии
        uniform float4 uTrailPoints[$$TRAIL_CAPACITY];

        // x, y = нормализованные [0..1] координаты, z = progress [0..1], w = envelope alpha
        uniform float4 uRipples[$$RIPPLE_CAPACITY];

        uniform float2 uTouchPos;
        uniform float uTouchEnergy;
        uniform float uPalmWarmth;
        uniform float uSomaticAgency;

        const float TWO_PI_C = 6.28318530;

        // Алгебраический расчёт (cos(6*theta), cos(12*theta)) без atan и разрыва ветви [-PI, +PI]
        float2 sixAndTwelveHarmonics(float2 delta) {
            float r = length(delta);
            if (r < 0.0005) return float2(1.0, 1.0);
            float2 d = delta / r;
            float2 c2 = float2(d.x * d.x - d.y * d.y, 2.0 * d.x * d.y);
            float2 c3 = float2(c2.x * d.x - c2.y * d.y, c2.x * d.y + c2.y * d.x);
            float h6 = c3.x * c3.x - c3.y * c3.y;
            float h12 = 2.0 * h6 * h6 - 1.0;
            return float2(h6, h12);
        }

        float ignDither(float2 pixelCoord) {
            float3 magic = float3(0.06711056, 0.00583715, 52.9829189);
            return fract(magic.z * fract(dot(pixelCoord, magic.xy))) - 0.5;
        }

        half3 linearToSrgb(float3 lin) {
            float3 c = clamp(lin, float3(0.0), float3(1.0));
            float3 low = c * 12.92;
            float3 high = 1.055 * pow(max(c, float3(0.00001)), float3(1.0 / 2.4)) - 0.055;
            return half3(mix(low, high, step(float3(0.0031308), c)));
        }

        // Плавная оптическая композиция без C0-гребней от max()
        void blendOpticalGlow(inout float3 accumLin, inout float transmittance, float3 colLin, float opacity) {
            float op = clamp(opacity, 0.0, 0.99);
            if (op <= 0.0005) return;
            accumLin = accumLin * (1.0 - op * 0.42) + colLin * op;
            transmittance *= (1.0 - op);
        }

        half4 main(float2 fragCoord) {
            float safeH = max(uResolution.y, 1.0);
            float2 uv = fragCoord / uResolution;
            float aspect = uResolution.x / safeH;

            // Масштаб вписывания гарантирует отсутствие обрезки в портретном S23 Ultra (aspect ~ 0.466)
            float fitScale = min(aspect, 1.0);
            float2 p = float2((uv.x - 0.5) * aspect, 0.5 - uv.y);
            float2 centerPoint = float2(0.0, uGravityShift);
            float2 fromCenter = p - centerPoint;
            float distCenter = length(fromCenter);

            float3 accumLin = float3(0.0);
            float transmittance = 1.0;

            // -----------------------------------------------------------------
            // 1. Органическая 6/12-лепестковая дыхательная мембрана 0.1 Гц + споры
            // -----------------------------------------------------------------
            if (uRespWeight > 0.01) {
                // Мягкое медленное вращение гармонических лепестков (без швов)
                float rotAngle = uTimeSec * 0.045;
                float cr = cos(rotAngle);
                float sr = sin(rotAngle);
                float2 rotDelta = float2(
                    fromCenter.x * cr - fromCenter.y * sr,
                    fromCenter.x * sr + fromCenter.y * cr
                );
                float2 harm = sixAndTwelveHarmonics(rotDelta);

                float petal6 = harm.x * fitScale * (0.011 + 0.016 * uBreathAperture);
                float petal12 = harm.y * fitScale * (0.004 + 0.006 * uBreathAperture);
                float breathRadius = fitScale * mix(0.118, 0.355, uBreathAperture) + petal6 + petal12;

                float ringDist = abs(distCenter - breathRadius);
                float crispWidth = fitScale * mix(0.018, 0.032, uBreathAperture);
                float veilWidth = fitScale * mix(0.068, 0.112, uBreathAperture);

                float crispRibbon = exp(-(ringDist * ringDist) / max(crispWidth * crispWidth, 0.00004));
                float softVeil = exp(-(ringDist * ringDist) / max(veilWidth * veilWidth, 0.0001));
                float coreAura = exp(-(distCenter * distCenter) / max(breathRadius * breathRadius * 0.72, 0.004)) * 0.24;

                // Деликатное внешнее эхо-кольцо при полном раскрытии вдоха
                float echoR = breathRadius * 1.19;
                float echoDist = abs(distCenter - echoR);
                float echoRing = exp(-(echoDist * echoDist) / max(veilWidth * veilWidth * 0.55, 0.0001)) * (0.14 * uBreathAperture);

                float3 breathCoreCol = mix(uHorizonColorLin, uAccentOrbColorLin, 0.38 + 0.42 * uBreathAperture);
                float3 breathRimCol = mix(breathCoreCol, uSunColorLin, 0.28 + 0.22 * uBreathAperture);

                float breathOp = clamp((crispRibbon * 0.44 + softVeil * 0.28 + coreAura + echoRing) * uRespWeight, 0.0, 0.85);
                float3 breathColor = mix(breathCoreCol, breathRimCol, clamp(crispRibbon * 0.75, 0.0, 1.0));
                blendOpticalGlow(accumLin, transmittance, breathColor, breathOp);

                // 12 мягко дышащих биолюминесцентных частиц вдоль лепесткового контура
                float moteAccum = 0.0;
                float moteRBase = breathRadius * 1.03;
                float moteRad2 = max(fitScale * fitScale * 0.00018, 0.00004);
                for (int i = 0; i < 12; i++) {
                    float fi = float(i);
                    float ang = fi * (TWO_PI_C / 12.0) + rotAngle * 0.65;
                    float radialDrift = moteRBase + sin(uTimeSec * 0.35 + fi * 1.7) * fitScale * 0.018;
                    float2 mPos = centerPoint + float2(cos(ang), sin(ang)) * radialDrift;
                    float2 dm = p - mPos;
                    float d2 = dot(dm, dm);
                    moteAccum += exp(-d2 / moteRad2) * (0.55 + 0.45 * sin(uTimeSec * 0.6 + fi * 2.1));
                }
                float moteOp = clamp(moteAccum * 0.22 * uRespWeight * (0.35 + 0.65 * uBreathAperture), 0.0, 0.55);
                blendOpticalGlow(accumLin, transmittance, mix(uAccentOrbColorLin, float3(1.0, 0.94, 0.84), 0.45), moteOp);
            }

            // -----------------------------------------------------------------
            // 2. Кардио-визуальный ореол телесной когерентности (57 BPM)
            // -----------------------------------------------------------------
            if (uCardioWeight > 0.01) {
                float heartRadius = fitScale * (0.095 + 0.072 * uCardioPulse);
                float heartHalo = exp(-(distCenter * distCenter) / max(heartRadius * heartRadius, 0.003));
                float horizonWarm = exp(-(p.y - uGravityShift) * (p.y - uGravityShift) * 95.0)
                    * exp(-p.x * p.x * 12.0) * (0.14 + 0.26 * uCardioPulse);

                float3 cardioTint = mix(uAccentOrbColorLin, float3(0.95, 0.54, 0.42), 0.46);
                float cOp = clamp((heartHalo * (0.12 + 0.28 * uCardioPulse) + horizonWarm * 0.45) * uCardioWeight, 0.0, 0.72);
                blendOpticalGlow(accumLin, transmittance, cardioTint, cOp);
            }

            // -----------------------------------------------------------------
            // 3. Периферические панорамные световые крылья (снижение туннельной угрозы)
            // -----------------------------------------------------------------
            if (uPeripheralAlpha > 0.01) {
                float edgeNormX = clamp(uPeripheralSpread, 0.30, 0.98) * 0.5 * aspect;
                float dyHor = p.y - uGravityShift;
                // Нежный параболический изгиб по краям кадра вместо жёсткой вертикальной полосы
                float curveShift = dyHor * dyHor * 0.16 * aspect;
                float dxLeft = abs(p.x + edgeNormX - curveShift);
                float dxRight = abs(p.x - edgeNormX + curveShift);

                float verticalWing = exp(-(dyHor * dyHor) * 5.2);
                float widthCoeff = 78.0 / max(aspect, 0.45);
                float leftWing = exp(-dxLeft * dxLeft * widthCoeff) * verticalWing;
                float rightWing = exp(-dxRight * dxRight * widthCoeff) * verticalWing;

                float wingOp = clamp((leftWing + rightWing) * uPeripheralAlpha * 0.52, 0.0, 0.74);
                float3 wingCol = mix(uHorizonColorLin, uAccentOrbColorLin, 0.38 + 0.22 * smoothstep(-0.2, 0.45, dyHor));
                blendOpticalGlow(accumLin, transmittance, wingCol, wingOp);
            }

            // -----------------------------------------------------------------
            // 4. Жемчужная ЭМДР-сфера + 18-точечный акварельный шлейф + отражение в озере
            // -----------------------------------------------------------------
            if (uBilateralVis > 0.01) {
                float spanHalf = 0.43 * aspect;
                float verticalCenter = uGravityShift + 0.048;

                // 4a. Акварельный шлейф (мягкое перо траектории)
                for (int i = 0; i < $$TRAIL_CAPACITY; i++) {
                    float4 tp = uTrailPoints[i];
                    if (tp.z > 0.004) {
                        float ageRatio = float(i) / float($$TRAIL_CAPACITY);
                        float2 trailPt = float2(tp.x * spanHalf, verticalCenter + tp.y);
                        float dTrail = length(p - trailPt);
                        float radiusT = fitScale * mix(0.036, 0.014, ageRatio);
                        float softDot = exp(-(dTrail * dTrail) / max(radiusT * radiusT, 0.00004));
                        float wOp = clamp(softDot * tp.z * 0.14 * uBilateralVis, 0.0, 0.48);
                        float3 wakeCol = mix(uHorizonColorLin, uAccentOrbColorLin, 0.65 - 0.35 * ageRatio);
                        blendOpticalGlow(accumLin, transmittance, wakeCol, wOp);
                    }
                }

                // 4b. Светящееся ядро сферы + корона на развороте у краёв
                float2 orbCenter = float2(uBilateralPos.x * spanHalf, verticalCenter + uBilateralPos.y);
                float dOrb = length(p - orbCenter);
                float coreRadius = fitScale * mix(0.042, 0.054, uBreathAperture * 0.35 + uBilateralTurnPulse * 0.65);

                float coreSphere = 1.0 - smoothstep(coreRadius * 0.18, coreRadius, dOrb);
                float innerHalo = exp(-(dOrb * dOrb) / max(coreRadius * coreRadius * 2.8, 0.0004));
                float edgeCorona = exp(-(dOrb * dOrb) / max(coreRadius * coreRadius * 8.5, 0.0012))
                    * uBilateralTurnPulse * (0.32 + 0.40 * uSaccadeMix);

                float orbOp = clamp((coreSphere * 0.94 + innerHalo * 0.50 + edgeCorona) * uBilateralVis, 0.0, 0.97);
                float3 orbCol = mix(uAccentOrbColorLin, float3(1.0, 0.97, 0.91), clamp(coreSphere * 0.72 + edgeCorona * 0.25, 0.0, 1.0));
                blendOpticalGlow(accumLin, transmittance, orbCol, orbOp);

                // 4c. Отражение ЭМДР-сферы на поверхности альпийского озера (с искажением от волн касаний)
                if (p.y < uGravityShift && uWaterReflectionWeight > 0.04) {
                    float depthWater = uGravityShift - p.y;
                    float shoreFade = smoothstep(0.0, 0.035, depthWater);

                    // Искажение отражения от естественной ряби и интерактивных касаний
                    float waveWobble = sin(depthWater * 62.0 - uTimeSec * 2.3 + p.x * 18.0) * 0.010 * (0.35 + depthWater)
                        + cos(depthWater * 105.0 + uTimeSec * 1.7 - p.x * 26.0) * 0.004;
                    for (int rIdx = 0; rIdx < $$RIPPLE_CAPACITY; rIdx++) {
                        float4 rp = uRipples[rIdx];
                        if (rp.w > 0.004) {
                            float2 rc = float2((rp.x - 0.5) * aspect, 0.5 - rp.y);
                            float rdDist = max(length(p - rc), 0.004);
                            float rBand = rdDist - rp.z * 0.52;
                            waveWobble += ((p.x - rc.x) / rdDist) * (-rBand * exp(-(rBand * rBand) / 0.00055)) * rp.w * 0.08;
                        }
                    }

                    float2 reflCenter = float2(orbCenter.x + waveWobble, uGravityShift - 0.048 - uBilateralPos.y * 0.72);
                    float spreadX = fitScale * 0.046 * (1.0 + depthWater * 1.35);
                    float spreadY = fitScale * 0.115 * (1.0 + depthWater * 1.85);
                    float2 dRefl = float2((p.x - reflCenter.x) / max(spreadX, 0.005), (p.y - reflCenter.y) / max(spreadY, 0.005));
                    float glintStreak = exp(-dot(dRefl, dRefl));
                    float waterRippleMask = 0.68 + 0.32 * sin(depthWater * 90.0 - uTimeSec * 3.1 + p.x * 12.0);

                    float reflOp = clamp(glintStreak * waterRippleMask * shoreFade * uBilateralVis * uWaterReflectionWeight * 0.44, 0.0, 0.62);
                    float3 reflCol = mix(uAccentOrbColorLin, uSunColorLin, 0.25);
                    blendOpticalGlow(accumLin, transmittance, reflCol, reflOp);
                }
            }

            // -----------------------------------------------------------------
            // 5. Интерактивные 3-гребневые водные волны (10 слотов) + тепло ладони
            // -----------------------------------------------------------------
            for (int i = 0; i < $$RIPPLE_CAPACITY; i++) {
                float4 rp = uRipples[i];
                if (rp.w > 0.004) {
                    float2 rCenter = float2((rp.x - 0.5) * aspect, 0.5 - rp.y);
                    float2 dVec = p - rCenter;

                    // Плавный переход к перспективно-сжатым эллипсам, когда центр волны на глади озера
                    float onWaterFactor = smoothstep(0.0, 0.04, uGravityShift - rCenter.y);
                    float2 metricDelta = float2(dVec.x, dVec.y * mix(1.0, 1.85, onWaterFactor));
                    float d = length(metricDelta);

                    float maxR = fitScale * 0.68;
                    float waveFront = rp.z * maxR;
                    float band = d - waveFront;

                    float wPrimary = fitScale * 0.022;
                    float wCapillary = fitScale * 0.015;
                    float primaryCrest = exp(-(band * band) / max(wPrimary * wPrimary, 0.00004));
                    float secondCrest = exp(-((band + fitScale * 0.036) * (band + fitScale * 0.036)) / max(wCapillary * wCapillary * 1.4, 0.00004)) * 0.56;
                    float thirdCrest = exp(-((band + fitScale * 0.064) * (band + fitScale * 0.064)) / max(wCapillary * wCapillary * 1.9, 0.00004)) * 0.28;

                    float crestSpecular = primaryCrest * (0.25 + 0.75 * smoothstep(-0.15, 0.45, dVec.y / max(d, 0.01)));
                    float dispWarm = exp(-((band - fitScale * 0.010) * (band - fitScale * 0.010)) / max(wCapillary * wCapillary, 0.00004));
                    float dispCool = exp(-((band + fitScale * 0.016) * (band + fitScale * 0.016)) / max(wCapillary * wCapillary, 0.00004));

                    float agencyMult = 0.46 + 0.54 * uSomaticAgency;
                    float waveOp = clamp((primaryCrest + secondCrest + thirdCrest) * rp.w * agencyMult * 0.78, 0.0, 0.85);
                    float3 baseRippleCol = mix(uHorizonColorLin, uAccentOrbColorLin, 0.55);
                    float3 dispersionTint = uSunColorLin * (dispWarm * 0.28 + crestSpecular * 0.34)
                        + float3(0.45, 0.76, 0.96) * (dispCool * 0.16);
                    blendOpticalGlow(accumLin, transmittance, baseRippleCol + dispersionTint, waveOp);
                }
            }

            // Соматическое тепло ладони / пальца (в мягком резонансе с сердцем и дыханием)
            if (uTouchEnergy > 0.01 || uPalmWarmth > 0.01) {
                float2 tCenter = float2((uTouchPos.x - 0.5) * aspect, 0.5 - uTouchPos.y);
                float dTouch = length(p - tCenter);
                float warmthRadius = fitScale * (0.088 + 0.105 * uPalmWarmth + 0.018 * uBreathAperture);
                float palmCore = exp(-(dTouch * dTouch) / max(warmthRadius * warmthRadius * 0.42, 0.0002));
                float palmHalo = exp(-(dTouch * dTouch) / max(warmthRadius * warmthRadius, 0.0004));

                float cardioSync = 1.0 + 0.16 * uCardioPulse * uCardioWeight;
                float palmOp = clamp((palmCore * 0.34 * uTouchEnergy + palmHalo * 0.42 * uPalmWarmth) * (0.40 + 0.60 * uSomaticAgency) * cardioSync, 0.0, 0.80);
                float3 warmAmber = mix(uAccentOrbColorLin, float3(1.0, 0.80, 0.52), 0.58);
                blendOpticalGlow(accumLin, transmittance, warmAmber, palmOp);
            }

            float finalAlpha = clamp(1.0 - transmittance, 0.0, 1.0);
            float alphaGate = smoothstep(0.0, 0.008, finalAlpha);
            if (alphaGate <= 0.001) {
                return half4(0.0, 0.0, 0.0, 0.0);
            }

            float3 unpremulLinear = accumLin / max(finalAlpha, 0.002);
            // Мягкое плечо компрессии свечения, сохраняющее пастельную ясность на ярких пересечениях
            unpremulLinear = unpremulLinear / (1.0 + max(unpremulLinear, float3(0.0)) * 0.25);

            half3 srgb = linearToSrgb(unpremulLinear);
            float dither = ignDither(fragCoord) * (1.0 / 255.0);
            half3 safeSrgb = clamp(srgb + half3(dither), half3(0.0), half3(1.0));
            half outAlpha = half(finalAlpha * alphaGate);
            return half4(safeSrgb * outAlpha, outAlpha);
        }
    """
}