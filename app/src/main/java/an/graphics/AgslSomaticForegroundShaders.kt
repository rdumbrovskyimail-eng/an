package an.graphics

/**
 * AGSL-шейдер переднего соматического, дыхательного и ЭМДР-слоя (Pass 2).
 *
 * Рисуется строго поверх мира (`worldNode`) в премультиплицированном `half4(srgb * alpha, alpha)`:
 * 1) 6-лепестковая органическая дыхательная мембрана 0.1 Гц без тригонометрических швов;
 * 2) Кардио-визуальный ореол телесной когерентности;
 * 3) Периферические панорамные маяки вдоль краёв AMOLED-панели;
 * 4) Двусторонняя биолюминесцентная ЭМДР-сфера, 18-точечный акварельный шлейф и её
 *    мягкое отражение на водной глади озера под горизонтом;
 * 5) 10 одновременных дисперсивных водных колец от касания пальцем с солнечным бликом
 *    и тёплым пятном очищения стекла под ладонью.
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

        // Алгебраический расчёт cos(6 * angle) без atan и разрывов ветви [-PI, +PI]
        float sixFoldHarmonic(float2 delta) {
            float r = length(delta);
            if (r < 0.0005) return 1.0;
            float2 d = delta / r;
            float2 c2 = float2(d.x * d.x - d.y * d.y, 2.0 * d.x * d.y);
            float2 c3 = float2(c2.x * d.x - c2.y * d.y, c2.x * d.y + c2.y * d.x);
            return c3.x * c3.x - c3.y * c3.y;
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

        half4 main(float2 fragCoord) {
            float safeH = max(uResolution.y, 1.0);
            float2 uv = fragCoord / uResolution;
            float aspect = uResolution.x / safeH;

            float2 p = float2((uv.x - 0.5) * aspect, 0.5 - uv.y);
            float2 centerPoint = float2(0.0, uGravityShift);
            float2 fromCenter = p - centerPoint;
            float distCenter = length(fromCenter);

            float3 accumLin = float3(0.0);
            float accumAlpha = 0.0;

            // -----------------------------------------------------------------
            // 1. Органическая 6-лепестковая дыхательная мембрана 0.1 Гц
            // -----------------------------------------------------------------
            if (uRespWeight > 0.01) {
                float petalWave = sixFoldHarmonic(fromCenter) * (0.012 + 0.014 * uBreathAperture);
                float breathRadius = mix(0.105, 0.335, uBreathAperture) + petalWave;
                float ringDist = abs(distCenter - breathRadius);
                float ringWidth = mix(0.052, 0.088, uBreathAperture);
                float ringGlow = exp(-(ringDist * ringDist) / max(ringWidth * ringWidth, 0.0001));
                float coreGlow = exp(-(distCenter * distCenter) / (breathRadius * breathRadius * 0.85 + 0.02)) * 0.26;

                float breathIntensity = (ringGlow * 0.52 + coreGlow) * uRespWeight;
                float3 breathColor = mix(uHorizonColorLin, uAccentOrbColorLin, 0.45 + 0.35 * uBreathAperture);
                accumLin += breathColor * breathIntensity;
                accumAlpha = max(accumAlpha, clamp(breathIntensity * 0.82, 0.0, 0.88));
            }

            // -----------------------------------------------------------------
            // 2. Кардио-визуальный ореол (тёплая соматосенсорная когерентность)
            // -----------------------------------------------------------------
            if (uCardioWeight > 0.01) {
                float heartRadius = 0.088 + 0.062 * uCardioPulse;
                float heartHalo = exp(-(distCenter * distCenter) / (heartRadius * heartRadius + 0.012));
                float3 cardioTint = mix(uAccentOrbColorLin, float3(0.92, 0.56, 0.46), 0.38);
                float cWeight = heartHalo * (0.14 + 0.24 * uCardioPulse) * uCardioWeight;
                accumLin += cardioTint * cWeight;
                accumAlpha = max(accumAlpha, clamp(cWeight * 0.90, 0.0, 0.72));
            }

            // -----------------------------------------------------------------
            // 3. Периферические панорамные маяки у краёв дисплея S23 Ultra
            // -----------------------------------------------------------------
            if (uPeripheralAlpha > 0.01) {
                float edgeNormX = clamp(uPeripheralSpread, 0.30, 0.98) * 0.5 * aspect;
                float dxLeft = abs(p.x + edgeNormX);
                float dxRight = abs(p.x - edgeNormX);
                float verticalBand = exp(-(p.y - uGravityShift) * (p.y - uGravityShift) * 6.5);

                float leftPillar = exp(-dxLeft * dxLeft * 120.0) * verticalBand;
                float rightPillar = exp(-dxRight * dxRight * 120.0) * verticalBand;
                float pillarGlow = (leftPillar + rightPillar) * uPeripheralAlpha * 0.58;

                accumLin += mix(uHorizonColorLin, uAccentOrbColorLin, 0.35) * pillarGlow;
                accumAlpha = max(accumAlpha, clamp(pillarGlow, 0.0, 0.78));
            }

            // -----------------------------------------------------------------
            // 4. ЭМДР сфера + 18-точечный шлейф + отражение сферы на воде
            // -----------------------------------------------------------------
            if (uBilateralVis > 0.01) {
                float spanHalf = 0.44 * aspect;
                float verticalCenter = uGravityShift + 0.045;

                // 4a. Акварельный шлейф
                for (int i = 0; i < $$TRAIL_CAPACITY; i++) {
                    float4 tp = uTrailPoints[i];
                    if (tp.z > 0.004) {
                        float2 trailPt = float2(tp.x * spanHalf, verticalCenter + tp.y);
                        float dTrail = length(p - trailPt);
                        float radiusT = mix(0.016, 0.042, 1.0 - float(i) / float($$TRAIL_CAPACITY));
                        float softDot = exp(-(dTrail * dTrail) / max(radiusT * radiusT, 0.0001));
                        float w = softDot * tp.z * 0.14;
                        accumLin += uAccentOrbColorLin * w;
                        accumAlpha = max(accumAlpha, clamp(w * 0.85, 0.0, 0.70));
                    }
                }

                // 4b. Основное светящееся ядро сферы
                float2 orbCenter = float2(uBilateralPos.x * spanHalf, verticalCenter + uBilateralPos.y);
                float dOrb = length(p - orbCenter);
                float coreRadius = mix(0.035, 0.043, uBreathAperture * 0.4 + uBilateralTurnPulse * 0.6);
                float coreSphere = 1.0 - smoothstep(coreRadius * 0.25, coreRadius, dOrb);
                float orbAura = exp(-(dOrb * dOrb) / (0.0045 + 0.0035 * uBilateralTurnPulse));
                float edgeBloom = exp(-(dOrb * dOrb) / 0.018) * uBilateralTurnPulse * (0.28 + 0.35 * uSaccadeMix);
                float orbIntensity = (coreSphere * 0.92 + orbAura * 0.55 + edgeBloom) * uBilateralVis;

                float3 orbColor = mix(uAccentOrbColorLin, float3(1.0, 0.96, 0.90), coreSphere * 0.50);
                accumLin += orbColor * orbIntensity;
                accumAlpha = max(accumAlpha, clamp(orbIntensity * 0.96, 0.0, 0.98));

                // 4c. Зеркальное бликовое отражение ЭМДР-сферы на поверхности озера (p.y < uGravityShift)
                if (p.y < uGravityShift && uWaterReflectionWeight > 0.05) {
                    float depthWater = uGravityShift - p.y;
                    float rippleWobble = sin(depthWater * 58.0 - uTimeSec * 2.2 + p.x * 16.0) * 0.012 * (0.4 + depthWater);
                    float2 reflOrbCenter = float2(orbCenter.x + rippleWobble, uGravityShift - 0.045 - uBilateralPos.y * 0.65);
                    float2 dRefl = float2((p.x - reflOrbCenter.x) * 1.45, (p.y - reflOrbCenter.y) * 0.42);
                    float dReflLen = dot(dRefl, dRefl);
                    float reflBeam = exp(-dReflLen / 0.0042) * uBilateralVis * uWaterReflectionWeight * 0.36;
                    accumLin += uAccentOrbColorLin * reflBeam;
                    accumAlpha = max(accumAlpha, clamp(reflBeam * 0.85, 0.0, 0.62));
                }
            }

            // -----------------------------------------------------------------
            // 5. Соматосенсорные волны касания (10 слотов) + солнечный блик + аура ладони
            // -----------------------------------------------------------------
            for (int i = 0; i < $$RIPPLE_CAPACITY; i++) {
                float4 rp = uRipples[i];
                if (rp.w > 0.004) {
                    float2 rCenter = float2((rp.x - 0.5) * aspect, 0.5 - rp.y);
                    float d = length(p - rCenter);
                    float maxR = 0.54;
                    float waveFront = rp.z * maxR;
                    float band = d - waveFront;

                    float primaryRing = exp(-(band * band) / 0.00052);
                    float secondaryRing = exp(-((band + 0.032) * (band + 0.032)) / 0.00088) * 0.55;
                    float crestSpecular = primaryRing * (0.25 + 0.75 * smoothstep(-0.1, 0.35, (p.y - rCenter.y) / max(d, 0.01)));

                    float agencyMult = 0.45 + 0.55 * uSomaticAgency;
                    float waveAmp = (primaryRing + secondaryRing) * rp.w * agencyMult;
                    float3 rippleColor = mix(uHorizonColorLin, uAccentOrbColorLin, 0.60) + uSunColorLin * (crestSpecular * 0.35);

                    accumLin += rippleColor * waveAmp;
                    accumAlpha = max(accumAlpha, clamp(waveAmp * 0.86, 0.0, 0.88));
                }
            }

            if (uTouchEnergy > 0.01 || uPalmWarmth > 0.01) {
                float2 tCenter = float2((uTouchPos.x - 0.5) * aspect, 0.5 - uTouchPos.y);
                float dTouch = length(p - tCenter);
                float warmthRadius = 0.065 + 0.078 * uPalmWarmth;
                float palmGlow = exp(-(dTouch * dTouch) / max(warmthRadius * warmthRadius, 0.0001));
                float palmAmp = palmGlow * (0.28 * uTouchEnergy + 0.42 * uPalmWarmth) * (0.35 + 0.65 * uSomaticAgency);
                float3 warmGold = mix(uAccentOrbColorLin, float3(1.0, 0.78, 0.48), 0.55);
                accumLin += warmGold * palmAmp;
                accumAlpha = max(accumAlpha, clamp(palmAmp, 0.0, 0.82));
            }

            float finalAlpha = clamp(accumAlpha, 0.0, 1.0);
            if (finalAlpha <= 0.001) {
                return half4(0.0, 0.0, 0.0, 0.0);
            }

            float3 unpremulLinear = accumLin / max(finalAlpha, 0.05);
            half3 srgb = linearToSrgb(unpremulLinear);
            float dither = ignDither(fragCoord) * (1.0 / 255.0);
            half3 safeSrgb = clamp(srgb + half3(dither), half3(0.0), half3(1.0));
            return half4(safeSrgb * half(finalAlpha), half(finalAlpha));
        }
    """
}