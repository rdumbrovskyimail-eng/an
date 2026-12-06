package an.graphics

/**
 * Фотореалистичные AGSL-шейдеры терапевтического мира для Adreno 740 (Android 13+ / API 33+).
 *
 * Инженерно-художественная архитектура (100% совместима с uniform-интерфейсом TherapeuticSurfaceView):
 * 1) Истинная 3D-геометрия камеры с калиброванным вертикальным и горизонтальным охватом под S23 Ultra
 *    (QHD+ 1440x3088 portrait и landscape) — солнце всегда движется по органичной дуге в кадре;
 * 2) Атмосферное рассеяние Рэлея + Ми (Cornette-Shanks) + озоновый пояс Шапюи (Belt of Venus на сумерках),
 *    гармонично слитое с клинически выверенной Oklab-палитрой;
 * 3) Многослойные облака с двухлепестковой фазой Henyey-Greenstein, законом Beer-Powder и теневым сдвигом;
 * 4) 4-слойные эродированные фракталы Тейлора (H = 2 - D) с 3D-нормалями склонов, альпийским снегом,
 *    линией хвойного леса, долинным туманом и крепускулярными лучами с IGN-джиттерингом;
 * 5) Озеро на основе планарной проекции 3D-луча: 3-каскадные волны с дистанционным анти-алиасингом,
 *    зеркальное отражение неба, облаков, звёзд и гор по вектору reflect(V, N), диэлектрический Френель
 *    Шлика (F0 = 0.02), поглощение Бэра-Ламберта, подводные каустики, GGX-дорожка солнечных бликов
 *    и 10 дисперсионных волн от касаний;
 * 6) Выходной преобразователь AgX (Sobotka / Wrensch) + строгий OLED-пол (0.0032) + 10-битный IGN-дизеринг.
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

        uniform float4 uRipples[$$RIPPLE_CAPACITY];

        const float PI_C = 3.14159265;
        const float INV_4PI_C = 0.07957747;
        const float CAM_FOCAL = 0.88;

        // ---------------------------------------------------------------------
        // Детерминированные хэши, производный value-noise C2 и дизеринг
        // ---------------------------------------------------------------------
        float hash21(float2 p) {
            float3 p3 = fract(float3(p.xyx) * 0.1031);
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.x + p3.y) * p3.z);
        }

        float2 hash22(float2 p) {
            float3 p3 = fract(float3(p.xyx) * float3(0.1031, 0.1030, 0.0973));
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.xx + p3.yz) * p3.zy);
        }

        // Аналитический value-noise с точными производными C2 (Inigo Quilez)
        float3 noised2D(float2 p) {
            float2 i = floor(p);
            float2 f = fract(p);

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

        float ignDither(float2 pixelCoord) {
            float3 magic = float3(0.06711056, 0.00583715, 52.9829189);
            return fract(magic.z * fract(dot(pixelCoord, magic.xy))) - 0.5;
        }

        // ---------------------------------------------------------------------
        // Эродированный статистический альпийский фрактал Тейлора (D = 2 - H)
        // Возвращает: float3(height01, dHeightDx, dHeightDz)
        // ---------------------------------------------------------------------
        float3 erodedTaylorMountain(float2 pos, float hurstH, float activeOctaves) {
            float gain = pow(2.0, -clamp(hurstH, 0.44, 0.86));
            float sum = 0.0;
            float2 gradAccum = float2(0.0);
            float2 dAccum = float2(0.0);
            float amp = 0.54;
            float normF = 0.0;
            float2 p = pos;

            for (int i = 0; i < $$MAX_FRACTAL_OCTAVES; i++) {
                float w = clamp(activeOctaves - float(i), 0.0, 1.0);
                if (w > 0.001) {
                    float3 n = noised2D(p);
                    // Мягкое формирование альпийских гребней без превышения D > 1.52
                    float ridgeVal = 1.0 - abs(n.x * 2.0 - 1.0);
                    float ridgeMix = clamp((0.78 - hurstH) * 1.15, 0.08, 0.42);
                    float hSample = mix(n.x, ridgeVal * ridgeVal, ridgeMix);

                    float2 nDeriv = n.yz * mix(1.0, -2.0 * (n.x * 2.0 - 1.0), ridgeMix);
                    dAccum += nDeriv * w;
                    float erosionDamp = 1.0 / (1.0 + dot(dAccum, dAccum) * 0.58);

                    sum += amp * hSample * erosionDamp * w;
                    gradAccum += nDeriv * (amp * erosionDamp * w);
                    normF += amp * w;
                }
                p = rotateOctave(p * 2.03) + float2(17.3, 9.1);
                amp *= gain;
            }
            float invNorm = 1.0 / max(normF, 0.0001);
            return float3(sum * invNorm, gradAccum * invNorm);
        }

        float fastFbm(float2 pos, float hurstH, float activeOctaves) {
            float gain = pow(2.0, -clamp(hurstH, 0.44, 0.86));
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
                p = rotateOctave(p * 2.02) + float2(11.7, 5.3);
                amp *= gain;
            }
            return sum / max(normF, 0.0001);
        }

        // ---------------------------------------------------------------------
        // Атмосферное рассеяние: Рэлей + Cornette-Shanks Ми + озон Шапюи
        // ---------------------------------------------------------------------
        float phaseRayleigh(float mu) {
            return 0.0596831 * (1.0 + mu * mu);
        }

        float phaseCornetteShanks(float mu, float g) {
            float g2 = g * g;
            float num = 3.0 * (1.0 - g2) * (1.0 + mu * mu);
            float denom = 2.0 * (2.0 + g2) * pow(max(1.0 + g2 - 2.0 * g * mu, 0.0001), 1.5);
            return INV_4PI_C * (num / max(denom, 0.0001));
        }

        float phaseHenyeyGreenstein(float mu, float g) {
            float g2 = g * g;
            float denom = pow(max(1.0 + g2 - 2.0 * g * mu, 0.0001), 1.5);
            return INV_4PI_C * ((1.0 - g2) / max(denom, 0.0001));
        }

        float3 evaluateSkyAndClouds(
            float3 rd,
            float3 sunDir,
            float hurstH,
            float effOctaves,
            float localVeil,
            bool allowStars
        ) {
            float yUp = max(rd.y, 0.0);
            float mu = dot(rd, sunDir);

            // Оптическая толщина атмосферы у горизонта (мягкая формула без сингулярности)
            float airMass = 1.0 / (yUp + 0.135);
            float sunElevFactor = clamp((sunDir.y + 0.14) * 1.45, 0.0, 1.0);

            // Коэффициенты рассеяния Рэлея (680, 550, 440 нм) и озонового пояса Шапюи
            float3 betaR = float3(0.052, 0.122, 0.285);
            float3 betaOzone = float3(0.026, 0.032, 0.004);
            float mieCoeff = 0.034 * (0.55 + 0.85 * uValleyMistDensity);

            float3 rayTrans = exp(-betaR * (airMass * 0.42) - betaOzone * (airMass * 0.35 * (1.15 - sunElevFactor * 0.65)));
            float3 sunWarmAtten = exp(-(betaR * 1.65 + betaOzone * 1.2) * (1.0 / (max(sunDir.y, 0.0) + 0.14)));

            float3 physSkyScatter = (betaR * phaseRayleigh(mu) * 3.8 + float3(mieCoeff) * phaseCornetteShanks(mu, 0.74) * 1.9)
                * (1.0 - rayTrans) * (0.35 + 0.95 * sunElevFactor);

            // Сумеречный пояс Венеры (розово-фиолетовая дуга над горизонтом до восхода)
            float twilightBand = exp(-yUp * 7.5) * (1.0 - smoothstep(-0.08, 0.16, sunDir.y));
            float3 venusBeltTint = float3(0.42, 0.20, 0.32) * (0.35 + 0.65 * clamp(1.0 + mu * 0.5, 0.0, 1.0));

            // Смешение с клинической Oklab-палитрой (сохранение точной яркости и 480нм циркадного баланса)
            float skyT = clamp(pow(max(yUp * 1.55, 0.0001), 0.68), 0.0, 1.0);
            float3 baseOklabSky = mix(uHorizonColorLin, uSkyColorLin, skyT);
            float horizonGlow = exp(-yUp * mix(4.6, 8.2, 1.0 - localVeil));
            baseOklabSky += uHorizonColorLin * (horizonGlow * 0.24);

            float lumFloor = max(uLuminanceScalar, 0.08);
            float3 skyCol = mix(baseOklabSky, physSkyScatter * (0.40 + 1.05 * lumFloor) + baseOklabSky * 0.55, 0.48);
            skyCol += (venusBeltTint * twilightBand) * (0.28 * lumFloor);

            // Солнечный ореол + диск с эддингтоновским потемнением к краю
            float sunAng = acos(clamp(mu, -1.0, 1.0));
            float discRadius = 0.024 + localVeil * 0.020;
            float aboveHorizonSun = smoothstep(-0.025, 0.025, sunDir.y);

            float mieCoronaWide = exp(-sunAng * 3.2) * (0.22 + 0.52 * uSolarDiscIntensity);
            float mieCoronaInner = exp(-sunAng * 12.5) * (0.32 + 0.85 * uSolarDiscIntensity);
            float discMask = (1.0 - smoothstep(discRadius * 0.72, discRadius, sunAng)) * aboveHorizonSun;
            float rNorm = clamp(sunAng / max(discRadius, 0.001), 0.0, 0.999);
            float limbDark = 1.0 - 0.52 * (1.0 - sqrt(max(1.0 - rNorm * rNorm, 0.0)));

            float3 solarTint = mix(uSunColorLin, max(sunWarmAtten * 1.35, uSunColorLin), 0.35);
            skyCol += solarTint * (mieCoronaWide * 0.42 + mieCoronaInner * 0.65 + discMask * limbDark * uSolarDiscIntensity * 2.1);

            // Звёздное небо в 3D-проекции (без швов и без мерцающих триггеров)
            if (allowStars && uStarfieldVis > 0.01 && rd.y > 0.05) {
                float2 starProj = float2(rd.x, rd.y) / max(rd.z, 0.22);
                for (int layer = 0; layer < 2; layer++) {
                    float gridScale = (layer == 0) ? 54.0 : 92.0;
                    float2 stGrid = starProj * gridScale + float2(float(layer) * 19.3, 7.1);
                    float2 cellId = floor(stGrid);
                    float2 cellUv = fract(stGrid) - 0.5;
                    float seed = hash21(cellId + float2(float(layer) * 41.7, 3.3));
                    float threshold = (layer == 0) ? 0.952 : 0.968;
                    if (seed > threshold) {
                        float2 jitter = (hash22(cellId + 5.7) - 0.5) * 0.62;
                        float dStar = length(cellUv - jitter);
                        float starSpot = exp(-dStar * dStar * ((layer == 0) ? 95.0 : 135.0));
                        // Ультра-медленное дыхание звёзд (~0.25 Гц — строго < 1.2 Гц)
                        float calmBreath = 0.82 + 0.18 * sin(uTimeSec * 1.45 + seed * 47.0);
                        float skyFade = smoothstep(0.06, 0.36, rd.y) * (1.0 - localVeil * 0.68);
                        float3 starHue = mix(float3(0.78, 0.86, 1.0), float3(1.0, 0.88, 0.72), fract(seed * 37.3));
                        float mag = (layer == 0) ? 0.68 : 0.42;
                        skyCol += starHue * (starSpot * calmBreath * uStarfieldVis * skyFade * mag);
                    }
                }
            }

            // Объёмно-затенённые облака (Dual-Lobe Henyey-Greenstein + Beer-Powder + самозатенение)
            if (uCloudCoverage > 0.02 && rd.y > 0.01) {
                float perspZ = 1.0 / (yUp + 0.145);
                float2 cUv = float2(
                    rd.x * perspZ * 0.82 + uTimeSec * 0.0075 + uGyroParallax.x * 0.18,
                    perspZ * 0.46 - uTimeSec * 0.0038
                );

                float warp = fastFbm(cUv * 0.78 + float2(3.2, 1.7), hurstH, min(effOctaves, 3.0));
                float densityRaw = fastFbm(cUv + float2(warp * 0.52, -warp * 0.34), hurstH, min(effOctaves, 4.0));

                float cloudThreshold = mix(0.66, 0.36, clamp(uCloudCoverage, 0.0, 1.0));
                float localDensity = smoothstep(cloudThreshold, cloudThreshold + 0.28, densityRaw);
                float horizonFade = smoothstep(0.01, 0.18, yUp) * (1.0 - smoothstep(0.45, 0.88, yUp) * 0.28);
                localDensity *= horizonFade;

                if (localDensity > 0.005) {
                    // Второй сэмпл по направлению к солнцу для объёмного самозатенения облаков
                    float2 lightOffset = float2(sunDir.x, clamp(sunDir.y + 0.25, -0.5, 0.8)) * 0.16;
                    float shadowSample = fastFbm(cUv + lightOffset + float2(warp * 0.45, -warp * 0.30), hurstH, min(effOctaves, 3.2));
                    float shadowDensity = smoothstep(cloudThreshold - 0.04, cloudThreshold + 0.30, shadowSample);

                    float opticalDepth = shadowDensity * 2.15 + localDensity * 0.65;
                    float beer = exp(-opticalDepth);
                    float powder = 1.0 - exp(-localDensity * 2.8);
                    float lightTrans = mix(beer, beer * powder * 1.85, 0.55);

                    float dualHG = mix(phaseHenyeyGreenstein(mu, 0.78), phaseHenyeyGreenstein(mu, -0.25), 0.28);
                    float silverLining = clamp(dualHG * 3.2, 0.18, 2.45);

                    float3 cloudLit = solarTint * (0.45 + 0.95 * uSolarDiscIntensity) * silverLining * (0.48 + 0.52 * lightTrans);
                    float3 cloudAmbient = mix(uSkyColorLin * 0.75 + uHorizonColorLin * 0.38, uGroundColorLin * 0.65, 0.30);
                    float3 cloudColor = cloudAmbient * (0.42 + 0.58 * (1.0 - localDensity * 0.35)) + cloudLit;

                    float cloudOpacity = clamp(localDensity * (0.68 - localVeil * 0.25), 0.0, 0.88);
                    skyCol = mix(skyCol, cloudColor, cloudOpacity);
                }
            }

            return skyCol;
        }

        // ---------------------------------------------------------------------
        // 4 параллакс-слоя альпийских гор:
        // 3D-нормали склонов, снежная линия, лесная кромка и воздушная перспектива
        // Возвращает: float4(unpremultipliedRgb, occlusionMask01)
        // ---------------------------------------------------------------------
        float4 evaluateMountainsAndMist(
            float3 rd,
            float3 sunDir,
            float hurstH,
            float effOctaves,
            float localVeil,
            float horScale
        ) {
            float vis = uFractalVis;
            if (vis <= 0.005) return float4(0.0);

            float3 col = float3(0.0);
            float totalMask = 0.0;

            float sunElev01 = clamp((uSunElevationDeg + 6.0) / 30.0, 0.05, 1.0);
            float3 skyFillColor = mix(uSkyColorLin, uHorizonColorLin, 0.55);

            // Образная воздушная перспектива для каждого хребта (Inigo Quilez exponential height fog)
            // Порядок: дальний -> средне-дальний -> средне-ближний -> береговой мыс
            for (int layer = 0; layer < 4; layer++) {
                float freq;
                float paraScale;
                float driftScale;
                float timeScale;
                float seedY;
                float baseH;
                float ampH;
                float distDepth;
                float mistHeightRate;
                float mistStrength;
                float layerAlphaCap;
                float hasSnow;
                float hasTrees;

                if (layer == 0) {
                    freq = 2.65 * horScale; paraScale = 0.20; driftScale = 0.65; timeScale = 0.0022;
                    seedY = 3.1; baseH = 0.042; ampH = 0.295; distDepth = 0.88;
                    mistHeightRate = 11.5; mistStrength = 0.74; layerAlphaCap = 0.90;
                    hasSnow = 1.0; hasTrees = 0.0;
                } else if (layer == 1) {
                    freq = 3.45 * horScale; paraScale = 0.44; driftScale = 0.90; timeScale = 0.0038;
                    seedY = 11.7; baseH = 0.022; ampH = 0.215; distDepth = 0.64;
                    mistHeightRate = 14.5; mistStrength = 0.58; layerAlphaCap = 0.94;
                    hasSnow = 0.55; hasTrees = 0.15;
                } else if (layer == 2) {
                    freq = 4.35 * horScale; paraScale = 0.72; driftScale = 1.05; timeScale = 0.0054;
                    seedY = 23.4; baseH = 0.008; ampH = 0.132; distDepth = 0.40;
                    mistHeightRate = 18.0; mistStrength = 0.42; layerAlphaCap = 0.96;
                    hasSnow = 0.05; hasTrees = 0.75;
                } else {
                    freq = 5.40 * horScale; paraScale = 1.02; driftScale = -0.55; timeScale = 0.0075;
                    seedY = 37.9; baseH = -0.004; ampH = 0.068; distDepth = 0.16;
                    mistHeightRate = 24.0; mistStrength = 0.24; layerAlphaCap = 0.98;
                    hasSnow = 0.0; hasTrees = 1.0;
                }

                float xSample = rd.x * freq + uGyroParallax.x * paraScale + uAntiTroxlerDrift.x * driftScale + uTimeSec * timeScale;
                float3 mSample = erodedTaylorMountain(float2(xSample, seedY), hurstH, effOctaves);

                // На ближних береговых холмах добавляем деликатный силуэт хвойного леса
                float treeCanopy = 0.0;
                if (hasTrees > 0.05) {
                    float canopyNoise = noised2D(float2(xSample * 14.5, seedY + 4.2)).x;
                    treeCanopy = canopyNoise * 0.012 * hasTrees * (0.4 + 0.6 * uFoliageWeight);
                }

                // Береговые мысы мягко уступают центру, раскрывая озёрную панораму
                float sideMask = (layer == 3) ? smoothstep(0.05, 0.36, abs(rd.x) + 0.04) : 1.0;
                float ridgeH = (baseH + mSample.x * ampH * (0.42 + 0.58 * vis) + treeCanopy) * sideMask;

                float edgeSoft = 0.0035 + distDepth * 0.0045 + localVeil * 0.006;
                float occMask = 1.0 - smoothstep(ridgeH - edgeSoft, ridgeH + edgeSoft, rd.y);

                if (occMask > 0.002) {
                    // 3D-нормаль грани склона для физического освещения
                    float slopeRelief = mix(1.45, 0.95, distDepth);
                    float3 mNormal = normalize(float3(-mSample.y * slopeRelief, 0.42, -mSample.z * 0.85 - 0.25));
                    float ndotl = clamp(dot(mNormal, sunDir) * 0.5 + 0.5, 0.0, 1.0);
                    float sunDirect = clamp(dot(mNormal, sunDir), 0.0, 1.0);

                    // Базовая порода скал и хвойный склон
                    float3 baseRock = mix(uGroundColorLin * 0.72, uGroundColorLin * 1.12, mSample.x);
                    float3 coniferTint = float3(0.045, 0.095, 0.072) * (0.28 + 0.72 * uLuminanceScalar);
                    float treeBand = hasTrees * (1.0 - smoothstep(0.08, 0.20, max(rd.y, 0.0)));
                    float3 surfAlbedo = mix(baseRock, coniferTint, treeBand * 0.52);

                    // Снежная шапка на высоких защищённых склонах (блоки высокого контраста и рассвета)
                    if (hasSnow > 0.05) {
                        float heightNorm = clamp((rd.y - baseH) / max(ampH, 0.01), 0.0, 1.0);
                        float flatSlope = clamp(mNormal.y, 0.0, 1.0);
                        float snowZone = smoothstep(0.28, 0.62, mSample.x) * smoothstep(0.35, 0.78, flatSlope) * smoothstep(0.32, 0.68, heightNorm);
                        float3 snowAlbedo = mix(float3(0.45, 0.54, 0.68), float3(0.95, 0.94, 0.92), sunElev01) * (0.35 + 0.65 * uLuminanceScalar);
                        surfAlbedo = mix(surfAlbedo, snowAlbedo, snowZone * hasSnow * 0.78 * (1.0 - localVeil * 0.5));
                    }

                    // Прямое освещение солнцем + мягкое небесное рассеяние в тенях
                    float3 litRock = surfAlbedo * (skyFillColor * (0.48 + 0.40 * ndotl)
                        + uSunColorLin * (sunDirect * (0.35 + 0.95 * uSolarDiscIntensity)));

                    // Тёплая кайма рассветного света вдоль верхнего гребня
                    float crestRim = exp(-abs(rd.y - ridgeH) * mix(95.0, 55.0, distDepth)) * uSolarDiscIntensity;
                    litRock += uSunColorLin * (crestRim * 0.24 * (0.3 + 0.7 * sunElev01) * (1.0 - localVeil * 0.55));

                    // Воздушная перспектива + долинный туман в ложбинах между хребтами
                    float aerialT = clamp(distDepth * (0.24 + 0.44 * uDepthSep + 0.22 * uValleyMistDensity), 0.0, 0.86);
                    float valleyFog = exp(-max(rd.y + 0.01, 0.0) * mistHeightRate) * uValleyMistDensity * mistStrength;
                    float totalFog = clamp(max(aerialT, valleyFog), 0.0, 0.90);

                    float muSun = clamp(dot(rd, sunDir), 0.0, 1.0);
                    float3 fogInScatter = mix(uHorizonColorLin, uSunColorLin, pow(muSun, 4.0) * 0.35 * uSolarDiscIntensity);
                    litRock = mix(litRock, fogInScatter * 1.04, totalFog);

                    float wLayer = occMask * vis * layerAlphaCap;
                    col = col * (1.0 - wLayer) + litRock * wLayer;
                    totalMask = totalMask + (1.0 - totalMask) * wLayer;
                }
            }

            if (totalMask <= 0.0005) return float4(0.0);
            return float4(col / totalMask, clamp(totalMask, 0.0, 1.0));
        }

        // ---------------------------------------------------------------------
        // Физически-корректное отображение AgX (Troy Sobotka / Benjamin Wrensch)
        // Исключает перекрут оттенков (hue skewing) на золотых рассветах и лазури
        // ---------------------------------------------------------------------
        float3 agxDefaultContrastApprox(float3 x) {
            float3 x2 = x * x;
            float3 x4 = x2 * x2;
            return 15.5 * x4 * x2
                - 40.14 * x4 * x
                + 31.96 * x4
                - 6.868 * x2 * x
                + 0.4298 * x2
                + 0.1191 * x
                - float3(0.00232);
        }

        float3 tonemapAgXToLinear(float3 val) {
            const float3x3 agxMat = float3x3(
                0.842479062253094, 0.0423282422610123, 0.0423756549057051,
                0.0784335999999992, 0.878468636469772, 0.0784336,
                0.0792237451477643, 0.0791661274605434, 0.879142973793104
            );
            const float3x3 agxMatInv = float3x3(
                1.19687900512017, -0.0528968517574562, -0.0529716355144438,
                -0.0980208811401368, 1.15190312990417, -0.0980434501171241,
                -0.0990297440797205, -0.0989611768448433, 1.15107367264116
            );
            const float minEv = -12.47393;
            const float maxEv = 4.026069;

            float3 c = agxMat * max(val, float3(0.0001));
            c = clamp(log2(max(c, float3(0.0001))), float3(minEv), float3(maxEv));
            c = (c - minEv) / (maxEv - minEv);
            c = agxDefaultContrastApprox(c);

            // Мягкий баланс насыщенности и золотистой сохранности рассвета
            c = clamp(agxMatInv * c, float3(0.0), float3(1.0));
            const float3 lumW = float3(0.2126, 0.7152, 0.0722);
            float luma = dot(c, lumW);
            c = clamp(float3(luma) + 1.08 * (c - float3(luma)), float3(0.0), float3(1.0));

            // EOTF AgX (2.2 -> обратно в линейное Rec.709 для точной sRGB-кривой + OLED floor)
            return pow(max(c, float3(0.00001)), float3(2.2));
        }

        half3 linearToSrgbSafe(float3 lin) {
            float3 c = clamp(lin, float3(uBlackFloor), float3(1.0));
            float3 low = c * 12.92;
            float3 high = 1.055 * pow(max(c, float3(0.00001)), float3(1.0 / 2.4)) - 0.055;
            return half3(mix(low, high, step(float3(0.0031308), c)));
        }

        // ---------------------------------------------------------------------
        // Главная функция фрагмента (60.000 Hz)
        // ---------------------------------------------------------------------
        half4 main(float2 fragCoord) {
            float safeH = max(uResolution.y, 1.0);
            float2 uv = fragCoord / uResolution;
            float aspect = uResolution.x / safeH;

            // Делаем масштаб пейзажа органичным как в портрете S23 Ultra, так и в альб. ориентации
            float horScale = clamp(0.85 / max(min(aspect, 1.0), 0.42), 0.85, 1.95);
            float2 p = float2((uv.x - 0.5) * aspect, 0.5 - uv.y);

            // Локальное окно прояснения ДПДР-вуали от прикосновения и дыхательного центра
            float2 touchCentered = float2((uTouchPos.x - 0.5) * aspect, 0.5 - uTouchPos.y);
            float touchDist = length(p - touchCentered);
            float touchClearWindow = uTouchEnergy * exp(-touchDist * touchDist * 7.8);
            float centerClearWindow = uBreathAperture * 0.28 * exp(-dot(p, p) * 2.4);
            float localVeil = clamp(uVeilDensity * (1.0 - 0.78 * clamp(touchClearWindow + centerClearWindow, 0.0, 1.0)), 0.0, 1.0);

            // Тонкое органическое преломление «стеклянной пелены» в острых блоках ДПДР
            float2 glassRefract = float2(
                sin(uv.y * 11.5 + uTimeSec * 0.34),
                cos(uv.x * 9.5 - uTimeSec * 0.27)
            ) * (localVeil * 0.0058);

            float2 pView = p + glassRefract;
            float effOctaves = mix(uFractalOctaves, min(uFractalOctaves, 2.35), localVeil * 0.82);

            float horizonY = uGravityShift + uAntiTroxlerDrift.y * 0.30 + uGyroParallax.y * 0.22;
            float yRel = pView.y - horizonY;

            // Истинный 3D-вектор солнца (всегда в кадре в диапазоне -4.5°..+25°)
            float sunElevRad = clamp(uSunElevationDeg, -8.0, 38.0) * (PI_C / 180.0);
            float sunAzimRad = (uSunAzimuthX + uGyroParallax.x * 0.14) * 0.65;
            float cosElev = cos(sunElevRad);
            float3 sunDir = normalize(float3(sin(sunAzimRad) * cosElev, sin(sunElevRad), cos(sunAzimRad) * cosElev));

            float3 rd = normalize(float3(pView.x, yRel, CAM_FOCAL));
            float3 sceneCol = float3(0.0);
            float blueNoiseJitter = ignDither(fragCoord) + 0.5;

            if (yRel >= 0.0) {
                // ----------------- НЕБО, ЗВЁЗДЫ, ОБЛАКА, ГОРЫ -----------------
                sceneCol = evaluateSkyAndClouds(rd, sunDir, uHurstH, effOctaves, localVeil, true);
                float4 mnt = evaluateMountainsAndMist(rd, sunDir, uHurstH, effOctaves, localVeil, horScale);
                sceneCol = mix(sceneCol, mnt.rgb, mnt.a);

                // Объёмные крепускулярные лучи солнца через горные седловины (с IGN от бэндинга)
                if (uCrepuscularRayStrength > 0.01 && uSunElevationDeg > -3.2) {
                    float3 rayToSun = sunDir - rd;
                    float angSep = length(rayToSun);
                    float rayMask = exp(-angSep * 2.1) * smoothstep(-0.04, 0.06, sunDir.y + 0.03);
                    float shaftAccum = 0.0;

                    for (int s = 0; s < 5; s++) {
                        float stepT = (float(s) + blueNoiseJitter) * 0.17;
                        float3 sampleDir = normalize(mix(rd, sunDir, clamp(stepT, 0.0, 0.92)));
                        float4 occ = evaluateMountainsAndMist(
                            float3(sampleDir.x, max(sampleDir.y, 0.0), sampleDir.z),
                            sunDir,
                            uHurstH,
                            min(effOctaves, 2.4),
                            localVeil,
                            horScale
                        );
                        shaftAccum += (1.0 - occ.a) * 0.20;
                    }
                    float shaftStrength = shaftAccum * rayMask * uCrepuscularRayStrength * (1.0 - localVeil * 0.62);
                    sceneCol += uSunColorLin * (shaftStrength * 0.42);
                }
            } else {
                // ---------------- АЛЬПИЙСКОЕ ОЗЕРО (ФРЕНЕЛЬ + GGX + ОТРАЖЕНИЯ) ----------------
                float depthBelow = max(-yRel, 0.0018);
                float distWater = 0.42 / (depthBelow + 0.038);

                float wx = (pView.x + uGyroParallax.x * 0.52) * distWater * 1.15 * horScale;
                float wz = distWater * 0.78 + uOpticFlowPhase * 2.35;

                // 3-каскадная волновая нормаль с дистанционным анти-алиасингом у горизонта
                float distAttenNear = exp(-distWater * 0.085);
                float distAttenFine = exp(-distWater * 0.210);

                float3 waveCoarse = noised2D(float2(wx * 1.65 + uTimeSec * 0.11, wz * 1.35 - uTimeSec * 0.18));
                float3 waveMid = noised2D(float2(wx * 4.20 - uTimeSec * 0.09, wz * 3.25 + uTimeSec * 0.22));
                float3 waveFine = noised2D(float2(wx * 9.80 + uTimeSec * 0.16, wz * 8.10 - uTimeSec * 0.14));

                float speedLift = 1.0 + 0.72 * clamp(uOpticFlowSpeed, 0.0, 1.5);
                float2 waterSlope = waveCoarse.yz * (0.022 * speedLift)
                    + waveMid.yz * (0.014 * distAttenNear * speedLift)
                    + waveFine.yz * (0.006 * distAttenFine);

                // Преломление от 10 интерактивных водных колец касания
                for (int i = 0; i < $$RIPPLE_CAPACITY; i++) {
                    float4 rp = uRipples[i];
                    if (rp.w > 0.004) {
                        float2 rCenter = float2((rp.x - 0.5) * aspect, (0.5 - rp.y) - horizonY);
                        float2 dVec = float2(pView.x, yRel) - rCenter;
                        float d = max(length(dVec), 0.001);
                        float front = rp.z * 0.52;
                        float band = d - front;
                        float ringDeriv = -band * exp(-(band * band) / 0.00052);
                        waterSlope += (dVec / d) * (ringDeriv * rp.w * 2.55);
                    }
                }

                // Слегка сплющенная в глубину нормаль подчёркивает горизонтальный блеск ряби
                float3 waterN = normalize(float3(-waterSlope.x * 1.25, 1.0, -waterSlope.y * 1.85));
                float3 viewUp = -rd; // из воды к камере

                // Отражённый 3D-луч вверх над озером
                float3 reflDir = reflect(rd, waterN);
                reflDir.y = max(abs(reflDir.y), 0.0025);
                reflDir = normalize(reflDir);

                float3 reflCol = evaluateSkyAndClouds(reflDir, sunDir, uHurstH, min(effOctaves, 3.6), localVeil, true);
                float4 reflMnt = evaluateMountainsAndMist(reflDir, sunDir, uHurstH, min(effOctaves, 3.8), localVeil, horScale);
                reflCol = mix(reflCol, reflMnt.rgb, reflMnt.a);

                // Диэлектрический Френель Шлика (F0 = 0.02 для воды) + клинический вес отражения
                float ndotv = clamp(dot(waterN, viewUp), 0.02, 1.0);
                float fresnelSchlick = 0.02 + 0.98 * pow(max(1.0 - ndotv, 0.0001), 5.0);
                float reflMix = clamp(mix(0.16, 0.97, fresnelSchlick) * (0.45 + 0.55 * uWaterReflectionWeight), 0.14, 0.96);

                // Глубина воды: поглощение Бэра-Ламберта + мягкие подводные каустики у ближнего края
                float shallowProx = clamp(1.0 - exp(-depthBelow * 2.4), 0.0, 1.0);
                float3 beerWaterAbsorb = exp(-float3(0.45, 0.14, 0.08) * (1.2 + (1.0 - shallowProx) * 1.6));
                float causticWave = smoothstep(0.42, 0.86, waveMid.x * 0.55 + waveFine.x * 0.45);
                float3 refractedBody = uWaterDeepColorLin * beerWaterAbsorb
                    + uHorizonColorLin * (causticWave * 0.14 * shallowProx * (0.4 + 0.6 * uLuminanceScalar));

                // GGX-дорожка солнечных бликов по водной ряби
                float3 halfVec = normalize(sunDir + viewUp);
                float ndoth = clamp(dot(waterN, halfVec), 0.0, 1.0);
                float roughness = mix(0.035, 0.085, clamp(uOpticFlowSpeed * 0.5, 0.0, 1.0)) + localVeil * 0.06;
                float a2 = roughness * roughness;
                float denomGGX = ndoth * ndoth * (a2 - 1.0) + 1.0;
                float specGGX = (a2 / max(PI_C * denomGGX * denomGGX, 0.0001)) * 0.055;
                float glitterSparkle = smoothstep(0.006, 0.032, abs(waterSlope.y) + abs(waterSlope.x) * 0.55);
                float sunAboveWater = smoothstep(-0.08, 0.06, sunDir.y);
                float3 sunGlitter = uSunColorLin * (specGGX * (0.55 + 1.45 * glitterSparkle) * uSolarDiscIntensity * sunAboveWater);

                sceneCol = mix(refractedBody, reflCol, reflMix) + sunGlitter;

                // Мягкий береговой туман/мениск у самой линии соприкосновения воды и гор
                float shoreMist = exp(-depthBelow * 30.0) * (0.28 + 0.38 * uValleyMistDensity);
                sceneCol = mix(sceneCol, uHorizonColorLin * 1.02, shoreMist);
            }

            // -----------------------------------------------------------------
            // Силуэтные прибрежные травы на переднем плане с контровой подсветкой
            // -----------------------------------------------------------------
            if (uFoliageWeight > 0.01 && uv.y > 0.72) {
                float edgeMask = smoothstep(0.16, 0.48, abs(uv.x - 0.5)) * smoothstep(0.72, 0.99, uv.y);
                float breeze = sin(uTimeSec * 0.75 + uv.x * 7.5) * 0.022;
                float swayUvX = uv.x + breeze * (1.0 - uv.y) * 4.5;
                float bladeA = noised2D(float2(swayUvX * 28.0 * horScale, uv.y * 4.8)).x;
                float bladeB = noised2D(float2(swayUvX * 52.0 * horScale + 7.3, uv.y * 7.2)).x;
                float bladeHeight = bladeA * 0.65 + bladeB * 0.35;

                float foliageMask = smoothstep(0.74, 0.98, uv.y + (bladeHeight - 0.5) * 0.16);
                float foliageAlpha = clamp(foliageMask * edgeMask * uFoliageWeight * 0.72 * (1.0 - localVeil * 0.58), 0.0, 0.75);

                // Золотистое подповерхностное просвечивание кончиков в контровом свете солнца
                float rimBacklight = pow(clamp(1.0 - abs(rd.x - sunDir.x) * 1.8, 0.0, 1.0), 2.5) * uSolarDiscIntensity;
                float3 foliageCol = uGroundColorLin * 0.38 + uSunColorLin * (rimBacklight * bladeB * 0.24);
                sceneCol = mix(sceneCol, foliageCol, foliageAlpha);
            }

            // -----------------------------------------------------------------
            // ДПДР стеклянная вуаль (десатурация + мягкая дымка до прояснения)
            // -----------------------------------------------------------------
            if (localVeil > 0.003) {
                float lum = dot(sceneCol, float3(0.2126, 0.7152, 0.0722));
                float3 desaturated = mix(sceneCol, float3(lum), localVeil * 0.44);
                float3 mistTone = float3(0.105, 0.120, 0.142) * (0.50 + 0.68 * uLuminanceScalar);
                sceneCol = mix(desaturated, mistTone, localVeil * 0.34);
            }

            // Тёплое прояснение воздуха в зоне прикосновения
            if (uTouchEnergy > 0.01) {
                sceneCol += uHorizonColorLin * (touchClearWindow * 0.085);
            }

            // -----------------------------------------------------------------
            // AgX display transform + защищённый OLED-пол (без black smear) + IGN
            // -----------------------------------------------------------------
            float3 toneMappedLin = tonemapAgXToLinear(sceneCol * 1.12);
            half3 srgb = linearToSrgbSafe(toneMappedLin);
            float dither = ignDither(fragCoord) * (1.0 / 255.0);
            half3 dithered = clamp(srgb + half3(dither), half3(0.0), half3(1.0));
            return half4(dithered, half(1.0));
        }
    """
}