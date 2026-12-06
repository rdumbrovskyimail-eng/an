package an.graphics

/**
 * Фотореалистичные AGSL-шейдеры терапевтического мира для Adreno 740 (Android 13+ / API 33+).
 *
 * Особенности реализации:
 * 1) Все расчёты света, тумана, воды и рассеяния выполняются в линейном световом пространстве,
 *    с последующим ACES Filmic тонемаппингом, конвертацией Rec.709 sRGB и 10-битным IGN-дизерингом;
 * 2) Все `smoothstep` используют строго возрастающие границы `edge0 < edge1`;
 * 3) Встроенная защита от NaN при `pow` и нормализации; нулевые аллокации в 60.000 Hz цикле.
 */
object AgslWorldLandscapeShaders {

    const val MAX_FRACTAL_OCTAVES: Int = 5
    const val RIPPLE_CAPACITY: Int = 10

    val WORLD_LANDSCAPE_AGSL: String = $$"""
        uniform float2 uResolution;
        uniform float uTimeSec;

        uniform float3 uSkyColorLin;
        uniform float3 uHorizonColorLin;
        uniform float3 uGroundColorLin;
        uniform float3 uSunColorLin;
        uniform float3 uWaterDeepColorLin;
        uniform float uLuminanceScalar;

        uniform float uSunElevationDeg;
        uniform float uSunAzimuthX;
        uniform float uSolarDiscIntensity;
        uniform float uCrepuscularRayStrength;
        uniform float uCloudCoverage;
        uniform float uValleyMistDensity;
        uniform float uWaterReflectionWeight;
        uniform float uStarfieldVis;
        uniform float uFoliageWeight;

        uniform float uHurstH;
        uniform float uFractalOctaves;
        uniform float uFractalVis;
        uniform float uVeilDensity;

        uniform float uOpticFlowPhase;
        uniform float uOpticFlowSpeed;
        uniform float uDepthSep;
        uniform float uGravityShift;

        uniform float2 uAntiTroxlerDrift;
        uniform float2 uGyroParallax;

        uniform float uBreathAperture;
        uniform float2 uTouchPos;
        uniform float uTouchEnergy;
        uniform float uBlackFloor;

        // x,y = нормализованные координаты [0..1], z = progress [0..1], w = envelope alpha
        uniform float4 uRipples[$$RIPPLE_CAPACITY];

        float hash21(float2 p) {
            float3 p3 = fract(float3(p.xyx) * 0.1031);
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.x + p3.y) * p3.z);
        }

        // Аналитический value-noise с точными производными C2 (Inigo Quilez): (value, d/dx, d/dy)
        float3 noised2D(float2 p) {
            float2 i = floor(p);
            float2 f = fract(p);

            // Квинтический Hermite u(f) и его точная производная du/df
            float2 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
            float2 du = 30.0 * f * f * (f * (f - 2.0) + 1.0);

            float a = hash21(i);
            float b = hash21(i + float2(1.0, 0.0));
            float c = hash21(i + float2(0.0, 1.0));
            float d = hash21(i + float2(1.0, 1.0));

            float k0 = a;
            float k1 = b - a;
            float k2 = c - a;
            float k3 = a - b - c + d;

            float val = k0 + k1 * u.x + k2 * u.y + k3 * u.x * u.y;
            float2 deriv = du * float2(k1 + k3 * u.y, k2 + k3 * u.x);
            return float3(val, deriv.x, deriv.y);
        }

        float2 rotateOctave(float2 p) {
            return float2(0.80 * p.x - 0.60 * p.y, 0.60 * p.x + 0.80 * p.y);
        }

        /**
         * Эродированный статистический фрактал Тейлора (H = 2 - D):
         * возвращает (height01, slopeGradX, slopeGradY).
         * Накопление квадрата градиента мягко сглаживает крутые склоны, имитируя природную эрозию.
         */
        float3 erodedTaylorMountain(float2 pos, float hurstH, float activeOctaves) {
            float gain = pow(2.0, -clamp(hurstH, 0.42, 0.88));
            float sum = 0.0;
            float2 gradAccum = float2(0.0);
            float2 dAccum = float2(0.0);
            float amp = 0.52;
            float normF = 0.0;
            float2 p = pos;

            for (int i = 0; i < $$MAX_FRACTAL_OCTAVES; i++) {
                float w = clamp(activeOctaves - float(i), 0.0, 1.0);
                if (w > 0.001) {
                    float3 n = noised2D(p);
                    dAccum += n.yz * w;
                    float erosionDamp = 1.0 / (1.0 + dot(dAccum, dAccum) * 0.65);
                    sum += amp * n.x * erosionDamp * w;
                    gradAccum += n.yz * (amp * erosionDamp * w);
                    normF += amp * w;
                }
                p = rotateOctave(p * 2.02) + float2(17.3, 9.1);
                amp *= gain;
            }
            float invNorm = 1.0 / max(normF, 0.0001);
            return float3(sum * invNorm, gradAccum * invNorm);
        }

        // Быстрый FBM для облаков и водной ряби
        float fastFbm(float2 pos, float hurstH, float activeOctaves) {
            float gain = pow(2.0, -clamp(hurstH, 0.42, 0.88));
            float sum = 0.0;
            float amp = 0.50;
            float normF = 0.0;
            float2 p = pos;
            for (int i = 0; i < $$MAX_FRACTAL_OCTAVES; i++) {
                float w = clamp(activeOctaves - float(i), 0.0, 1.0);
                if (w > 0.001) {
                    sum += amp * noised2D(p).x * w;
                    normF += amp * w;
                }
                p = rotateOctave(p * 2.03) + float2(11.7, 5.3);
                amp *= gain;
            }
            return sum / max(normF, 0.0001);
        }

        // Вычисление неба + солнца + облаков + звёзд для произвольного направления взгляда (используется и в отражении озера)
        float3 evaluateSkyAndClouds(
            float2 rayP,
            float2 sunPos,
            float hurstH,
            float effOctaves,
            float localVeil
        ) {
            float yPos = max(rayP.y, 0.0);
            float skyT = clamp(yPos * 1.48, 0.0, 1.0);
            float3 baseSky = mix(uHorizonColorLin, uSkyColorLin, pow(max(skyT, 0.0001), 0.70));

            // Мягкая тёплая дымка вдоль линии горизонта
            float horizonGlow = exp(-yPos * mix(5.0, 9.0, 1.0 - localVeil));
            baseSky += uHorizonColorLin * (horizonGlow * 0.24);

            // Ми-рассеяние вокруг солнца + солнечный диск
            float2 toSun = rayP - sunPos;
            float sunDist = length(toSun);
            float mieWide = exp(-sunDist * 2.15) * (0.28 + 0.48 * uSolarDiscIntensity);
            float mieTight = exp(-sunDist * 8.50) * (0.35 + 0.75 * uSolarDiscIntensity);
            float discSharp = 1.0 - smoothstep(0.022, 0.048 + localVeil * 0.04, sunDist);

            float3 skyCol = baseSky + uSunColorLin * (mieWide * 0.42 + mieTight * 0.55 + discSharp * uSolarDiscIntensity * 1.15);

            // Мягкие звёзды в ранней фазе сумерек (без резкого мерцания)
            if (uStarfieldVis > 0.01 && yPos > 0.06) {
                float2 starGrid = rayP * 48.0;
                float2 cellId = floor(starGrid);
                float2 cellUv = fract(starGrid) - 0.5;
                float seed = hash21(cellId);
                if (seed > 0.945) {
                    float2 offset = float2(hash21(cellId + 3.1) - 0.5, hash21(cellId + 7.7) - 0.5) * 0.55;
                    float dStar = length(cellUv - offset);
                    float starPoint = exp(-dStar * dStar * 75.0);
                    float slowTwinkle = 0.75 + 0.25 * sin(uTimeSec * 0.8 + seed * 62.8);
                    float skyFade = smoothstep(0.06, 0.34, yPos) * (1.0 - localVeil * 0.65);
                    skyCol += float3(0.85, 0.90, 1.0) * (starPoint * slowTwinkle * uStarfieldVis * skyFade * 0.45);
                }
            }

            // Объёмные облака со сдвигом домена (Domain Warping) и подсветкой от солнца
            if (uCloudCoverage > 0.02 && yPos > 0.01) {
                float cloudPersp = 0.35 / (yPos + 0.26);
                float2 cUv = float2(
                    rayP.x * cloudPersp * 1.15 + uTimeSec * 0.008 + uGyroParallax.x * 0.22,
                    cloudPersp * 0.75 - uTimeSec * 0.004
                );
                float warp = fastFbm(cUv * 0.8 + float2(3.2, 1.7), hurstH, min(effOctaves, 3.0));
                float densityRaw = fastFbm(cUv + float2(warp * 0.55, -warp * 0.35), hurstH, min(effOctaves, 3.8));
                float cloudThreshold = mix(0.68, 0.38, clamp(uCloudCoverage, 0.0, 1.0));
                float cloudMask = smoothstep(cloudThreshold, cloudThreshold + 0.28, densityRaw);
                cloudMask *= smoothstep(0.01, 0.20, yPos) * (1.0 - smoothstep(0.48, 0.88, yPos) * 0.35);

                // Освещение краёв облаков солнцем (silver/amber lining)
                float forwardScatter = exp(-sunDist * 2.8) * (1.0 - cloudMask * 0.45);
                float3 cloudLit = mix(uSkyColorLin * 1.25 + uHorizonColorLin * 0.35, uSunColorLin * 1.35, 0.35 + 0.55 * forwardScatter);
                float3 cloudShadow = mix(uSkyColorLin, uGroundColorLin, 0.22);
                float3 cloudColor = mix(cloudLit, cloudShadow, smoothstep(0.35, 0.85, densityRaw) * 0.45);

                skyCol = mix(skyCol, cloudColor, cloudMask * (0.58 - localVeil * 0.22));
            }

            return skyCol;
        }

        /**
         * Оценка многослойных гор и долинного тумана для заданного горизонтального луча.
         * Возвращает: float4(colorLin.rgb, mountainOcclusionMask01)
         */
        float4 evaluateMountainsAndMist(
            float2 rayP,
            float2 sunPos,
            float hurstH,
            float effOctaves,
            float localVeil
        ) {
            float3 col = float3(0.0);
            float totalMask = 0.0;
            float vis = uFractalVis;
            if (vis <= 0.005) return float4(0.0);

            float sunDirX = clamp(sunPos.x - rayP.x, -1.0, 1.0);
            float sunHeight = clamp((uSunElevationDeg + 5.0) / 28.0, 0.05, 1.0);

            // Слой 1: Дальние альпийские пики (высокая воздушная перспектива)
            {
                float xFar = rayP.x * 1.45 + uGyroParallax.x * 0.24 + uAntiTroxlerDrift.x * 0.75 + uTimeSec * 0.003;
                float3 mFar = erodedTaylorMountain(float2(xFar, 3.1), hurstH, effOctaves);
                float hFar = 0.035 + (mFar.x - 0.32) * 0.28 * (0.45 + 0.55 * vis);
                float maskFar = 1.0 - smoothstep(hFar - 0.012, hFar + 0.018, rayP.y);

                float slopeShade = clamp(0.5 + 0.45 * mFar.y * sunDirX + 0.25 * sunHeight, 0.15, 1.0);
                float3 rockFar = mix(uGroundColorLin, uHorizonColorLin, 0.48 + 0.20 * uDepthSep);
                rockFar += uSunColorLin * (slopeShade * 0.14 * uSolarDiscIntensity);

                // Долинный туман у основания дальних гор
                float mistFar = exp(-max(rayP.y + 0.02, 0.0) * 14.0) * uValleyMistDensity * 0.65;
                rockFar = mix(rockFar, uHorizonColorLin * 1.05, mistFar);

                col = mix(col, rockFar, maskFar * vis * 0.85);
                totalMask = max(totalMask, maskFar * vis * 0.85);
            }

            // Слой 2: Средние хребты с тёплой каймой гребня и туманом в ложбине
            {
                float xMid = rayP.x * 2.20 + uGyroParallax.x * 0.62 + uAntiTroxlerDrift.x * 1.05 + uTimeSec * 0.005;
                float3 mMid = erodedTaylorMountain(float2(xMid, 11.7), hurstH, effOctaves);
                float hMid = -0.012 + (mMid.x - 0.34) * 0.24 * (0.50 + 0.60 * vis);
                float maskMid = 1.0 - smoothstep(hMid - 0.009, hMid + 0.014, rayP.y);

                float crestRim = exp(-abs(rayP.y - hMid) * 85.0) * uSolarDiscIntensity;
                float slopeMid = clamp(0.45 + 0.50 * mMid.y * sunDirX, 0.12, 1.0);
                float3 rockMid = mix(uGroundColorLin, uHorizonColorLin, 0.28 + 0.16 * uDepthSep);
                rockMid += uSunColorLin * ((slopeMid * 0.16 + crestRim * 0.28) * (1.0 - localVeil * 0.5));

                float mistMid = exp(-max(rayP.y + 0.03, 0.0) * 18.0) * uValleyMistDensity * 0.48;
                rockMid = mix(rockMid, uHorizonColorLin, mistMid);

                float wMid = maskMid * vis * 0.92;
                col = mix(col, rockMid, wMid);
                totalMask = max(totalMask, wMid);
            }

            // Слой 3: Ближний береговой массив над водой
            {
                float xNear = rayP.x * 3.15 + uGyroParallax.x * 1.10 - uAntiTroxlerDrift.x * 0.55 + uTimeSec * 0.008;
                float3 mNear = erodedTaylorMountain(float2(xNear, 27.4), hurstH, effOctaves);
                float hNear = -0.055 + (mNear.x - 0.36) * 0.14 * (0.45 + 0.55 * vis);
                float maskNear = 1.0 - smoothstep(hNear - 0.006, hNear + 0.010, rayP.y);

                float3 rockNear = mix(uGroundColorLin * 0.78, uHorizonColorLin, 0.10 * (1.0 - uDepthSep));
                rockNear += uSunColorLin * (clamp(0.4 + 0.4 * mNear.y * sunDirX, 0.0, 1.0) * 0.10 * uSolarDiscIntensity);

                float wNear = maskNear * vis * 0.97;
                col = mix(col, rockNear, wNear);
                totalMask = max(totalMask, wNear);
            }

            return float4(col, clamp(totalMask, 0.0, 1.0));
        }

        // ACES Filmic тонемаппинг (Krzysztof Narkowicz): сохраняет натуральные переходы яркого солнца и воды
        float3 acesFilmicToneMap(float3 x) {
            float3 a = x * (2.51 * x + 0.03);
            float3 b = x * (2.43 * x + 0.59) + 0.14;
            return clamp(a / max(b, float3(0.0001)), float3(0.0), float3(1.0));
        }

        // Interleaved Gradient Noise (Jorge Jimenez) для 10-битного сглаживания OLED-градиентов
        float ignDither(float2 pixelCoord) {
            float3 magic = float3(0.06711056, 0.00583715, 52.9829189);
            return fract(magic.z * fract(dot(pixelCoord, magic.xy))) - 0.5;
        }

        half3 linearToSrgbSafe(float3 lin) {
            float3 c = clamp(lin, float3(uBlackFloor), float3(1.0));
            float3 low = c * 12.92;
            float3 high = 1.055 * pow(max(c, float3(0.00001)), float3(1.0 / 2.4)) - 0.055;
            return half3(mix(low, high, step(float3(0.0031308), c)));
        }

        half4 main(float2 fragCoord) {
            float safeH = max(uResolution.y, 1.0);
            float2 uv = fragCoord / uResolution;
            float aspect = uResolution.x / safeH;

            float2 p = float2((uv.x - 0.5) * aspect, 0.5 - uv.y);

            // Локальное очищение «матового стекла» под дыханием и в точке касания пальцем
            float2 touchCentered = float2((uTouchPos.x - 0.5) * aspect, 0.5 - uTouchPos.y);
            float touchDist = length(p - touchCentered);
            float touchClearWindow = uTouchEnergy * exp(-touchDist * touchDist * 7.5);
            float centerClearWindow = uBreathAperture * 0.28 * exp(-dot(p, p) * 2.4);
            float localVeil = clamp(uVeilDensity * (1.0 - 0.78 * clamp(touchClearWindow + centerClearWindow, 0.0, 1.0)), 0.0, 1.0);

            // Дыхательная рефракция сквозь полупрозрачную вуаль (без искажений после снятия вуали)
            float2 glassRefract = float2(
                sin(uv.y * 12.0 + uTimeSec * 0.35),
                cos(uv.x * 10.0 - uTimeSec * 0.28)
            ) * (localVeil * 0.0065);

            float2 pView = p + glassRefract;
            float effOctaves = mix(uFractalOctaves, min(uFractalOctaves, 2.35), localVeil * 0.82);

            float horizonY = uGravityShift + uAntiTroxlerDrift.y * 0.32 + uGyroParallax.y * 0.24;
            float yRel = pView.y - horizonY;

            // Положение солнца над линией горизонта
            float sunElevNorm = clamp(uSunElevationDeg / 45.0, -0.14, 0.72);
            float2 sunPos = float2(uSunAzimuthX + uGyroParallax.x * 0.16, sunElevNorm);
            float2 raySky = float2(pView.x, max(yRel, 0.0));

            float3 sceneCol;

            if (yRel >= 0.0) {
                // -------------------------------------------------------------
                // ВЕРХНЯЯ ПОЛУСФЕРА: Небо, облака, горы и сумеречные лучи
                // -------------------------------------------------------------
                sceneCol = evaluateSkyAndClouds(raySky, sunPos, uHurstH, effOctaves, localVeil);
                float4 mnt = evaluateMountainsAndMist(raySky, sunPos, uHurstH, effOctaves, localVeil);
                sceneCol = mix(sceneCol, mnt.rgb, mnt.a);

                // Объёмные лучи солнца (Crepuscular God Rays) сквозь горные перевалы
                if (uCrepuscularRayStrength > 0.01 && uSunElevationDeg > -2.5) {
                    float2 rayVec = sunPos - raySky;
                    float rayLen = length(rayVec);
                    float rayAngleMask = exp(-rayLen * 1.45);
                    float beamAccum = 0.0;
                    for (int s = 1; s <= 4; s++) {
                        float tStep = float(s) * 0.20;
                        float2 sampleRay = mix(raySky, sunPos, tStep);
                        float4 occ = evaluateMountainsAndMist(
                            float2(sampleRay.x, max(sampleRay.y, 0.0)),
                            sunPos,
                            uHurstH,
                            min(effOctaves, 2.5),
                            localVeil
                        );
                        beamAccum += (1.0 - occ.a) * 0.25;
                    }
                    float rayScatter = beamAccum * rayAngleMask * uCrepuscularRayStrength * (1.0 - localVeil * 0.65);
                    sceneCol += uSunColorLin * (rayScatter * 0.34);
                }
            } else {
                // -------------------------------------------------------------
                // НИЖНЯЯ ПОЛУСФЕРА: Зеркальное горное озеро, Френель, рябь и Optic Flow
                // -------------------------------------------------------------
                float depthBelow = max(-yRel, 0.0015);
                float invDepth = 1.0 / (depthBelow + 0.055);

                // Перспективное отображение водной поверхности для оптического потока (шаг 1.1 м/с)
                float waterZ = invDepth * 0.50 + uOpticFlowPhase * 2.25;
                float waterX = (pView.x + uGyroParallax.x * 0.72) * invDepth * 0.40;

                // Аналитические градиенты капиллярной водной ряби (2 сдвинутых слоя FBM)
                float3 waveA = noised2D(float2(waterX * 2.4 + uTimeSec * 0.14, waterZ * 1.65 - uTimeSec * 0.22));
                float3 waveB = noised2D(float2(waterX * 4.9 - uTimeSec * 0.11, waterZ * 3.10 + uTimeSec * 0.18));
                float2 waterNormalSlope = (waveA.yz * 0.65 + waveB.yz * 0.35) * (0.018 + 0.018 * clamp(uOpticFlowSpeed, 0.0, 1.5));

                // Интерактивное искривление отражения от 10 волн касания пальцем
                for (int i = 0; i < $$RIPPLE_CAPACITY; i++) {
                    float4 rp = uRipples[i];
                    if (rp.w > 0.004) {
                        float2 rCenter = float2((rp.x - 0.5) * aspect, (0.5 - rp.y) - horizonY);
                        float2 dVec = float2(pView.x, yRel) - rCenter;
                        float d = max(length(dVec), 0.001);
                        float front = rp.z * 0.52;
                        float band = d - front;
                        float ringDeriv = -band * exp(-(band * band) / 0.00055);
                        waterNormalSlope += (dVec / d) * (ringDeriv * rp.w * 2.4);
                    }
                }

                // Отражённый луч наверх (y > 0) с преломлением от ряби и волн
                float2 reflRay = float2(
                    pView.x + waterNormalSlope.x * 0.85,
                    max(depthBelow + waterNormalSlope.y * 0.45, 0.002)
                );

                float3 reflCol = evaluateSkyAndClouds(reflRay, sunPos, uHurstH, min(effOctaves, 3.6), localVeil);
                float4 reflMnt = evaluateMountainsAndMist(reflRay, sunPos, uHurstH, min(effOctaves, 3.8), localVeil);
                reflCol = mix(reflCol, reflMnt.rgb, reflMnt.a);

                // Закон Френеля (Schlick): у горизонта отражение зеркальное, ближе к низу экрана просвечивает глубина воды
                float viewCos = clamp(depthBelow * 1.65, 0.0, 1.0);
                float fresnel = 0.14 + 0.86 * pow(max(1.0 - viewCos, 0.0001), 3.6);
                float reflFactor = clamp(fresnel * uWaterReflectionWeight, 0.12, 0.96);

                // Глубина воды и мягкие солнечные каустики на мелководье
                float caustic = smoothstep(0.45, 0.85, waveA.x * 0.6 + waveB.x * 0.4) * (1.0 - viewCos * 0.4);
                float3 deepWater = uWaterDeepColorLin + uHorizonColorLin * (caustic * 0.12);

                // Солнечная мерцающая дорожка на гребнях волн (без резкого стробинга!)
                float glitterAlign = exp(-abs(reflRay.x - sunPos.x) * 5.2);
                float glitterSparkle = smoothstep(0.010, 0.036, abs(waterNormalSlope.y) + abs(waterNormalSlope.x) * 0.5);
                float3 sunGlitter = uSunColorLin * (glitterAlign * glitterSparkle * uSolarDiscIntensity * 0.65);

                sceneCol = mix(deepWater, reflCol, reflFactor) + sunGlitter;

                // Мягкая линия береговой дымки на самом стыке горы и воды
                float shoreMist = exp(-depthBelow * 34.0) * (0.28 + 0.35 * uValleyMistDensity);
                sceneCol = mix(sceneCol, uHorizonColorLin, shoreMist);
            }

            // -----------------------------------------------------------------
            // Лёгкий силуэт прибрежных трав у нижних углов (периферическая рамка глубины)
            // -----------------------------------------------------------------
            if (uFoliageWeight > 0.01 && uv.y > 0.72) {
                float edgeMask = smoothstep(0.18, 0.48, abs(uv.x - 0.5)) * smoothstep(0.72, 0.99, uv.y);
                float wind = sin(uTimeSec * 0.65 + uv.x * 8.0) * 0.025;
                float bladeField = noised2D(float2((uv.x + wind * (1.0 - uv.y) * 4.0) * 26.0, uv.y * 5.5)).x;
                float heightMask = smoothstep(0.75, 0.98, uv.y + (bladeField - 0.5) * 0.14);
                float foliageAlpha = clamp(heightMask * edgeMask * uFoliageWeight * 0.62 * (1.0 - localVeil * 0.6), 0.0, 0.65);
                sceneCol = mix(sceneCol, uGroundColorLin * 0.45, foliageAlpha);
            }

            // -----------------------------------------------------------------
            // Аналитическая вуаль диссоциации («матовое стекло») + локальное прояснение
            // -----------------------------------------------------------------
            if (localVeil > 0.003) {
                float lum = dot(sceneCol, float3(0.2126, 0.7152, 0.0722));
                float3 desaturated = mix(sceneCol, float3(lum), localVeil * 0.42);
                float3 mistTone = float3(0.11, 0.125, 0.145) * (0.55 + 0.65 * uLuminanceScalar);
                sceneCol = mix(desaturated, mistTone, localVeil * 0.36);
            }

            if (uTouchEnergy > 0.01) {
                sceneCol += uHorizonColorLin * (touchClearWindow * 0.075);
            }

            // ACES тонемаппинг -> линейный sRGB -> 10-битный IGN дизеринг
            float3 toneMapped = acesFilmicToneMap(sceneCol);
            half3 srgb = linearToSrgbSafe(toneMapped);
            float dither = ignDither(fragCoord) * (1.0 / 255.0);
            half3 dithered = clamp(srgb + half3(dither), half3(0.0), half3(1.0));
            return half4(dithered, 1.0);
        }
    """
}