# BnCam offline colour laboratory

From the repository root on the prepared workstation

    python tools/color_lab/run.py --suite smoke
    python tools/color_lab/run.py --suite regression
    python tools/color_lab/run.py --suite full --archive

Full runs include the private inbox. Add --archive to include local work, build and _trainin_local DNGs. The latter was used for 5D. Add repeated --input arguments for additional ZIPs, DNGs or dataset directories.

    python tools/color_lab/run.py --suite dng-replay --input "C:\Users\shuve\Downloads\Telegram Desktop\Fotos na 5c.zip" --input "C:\Users\shuve\Downloads\Telegram Desktop\Debug na 5c.zip"

Other suites are matrices, awb, warm-colours, highlights, gamut and preview-parity. All run the native RawColorTest and cube. Regression runs the synthetic gates without requiring personal files. Review threshold assertions when deliberately changing policy. A failed gate exits nonzero. Use --cpu-only for a reduced diagnostic without Vulkan. Missing GPU results are omitted. Use --out for an alternate private output directory. Default is build/color_lab/<suite>. Rebuild HTML from saved tables and panels with build/color_lab/env/Scripts/python tools/color_lab/report.py build/color_lab/full.

## Offline setup
No Android app, ADB, network or camera is used during execution. An existing virtual environment is selected automatically. For a fresh install use the pinned Python 3.14 environment and cached packages or a local wheel directory.

    python -m venv build/color_lab/env
    build/color_lab/env/Scripts/python -m pip install -r tools/color_lab/requirements.txt

Set BNCAM_LAB_EXTERNAL=1 to keep an existing interpreter. Default C++17 compiler is ziglang 0.14.1 from the venv. Override CXX with an executable path. GLSLC or the installed Android NDK shader-tools supplies glslc. Compile target Vulkan 1.1 with -O. Existing host kernel helper app/src/test/cpp/test_raw_statistics.py chooses the last enumerated device. Use an installed software ICD if required. The test machine used an RTX 2060, without Khronos validation layers. Java defaults to Android Studio jbr or PATH. JAVA_LAB overrides it. The Android SDK is resolved via ANDROID_HOME or the Windows default. Kotlin probes use Gradle's local Kotlin compiler, stdlib, script runtime and reflect 2.2.10 cache plus coroutines and annotations. Populate this via the project's normal Gradle setup if missing. The Android jar supplies types only. Bounds and point declarations are extracted verbatim. None of the production sources is changed. The scripts use the repository's existing uncommitted 5C files too.

## Outputs and interpretation
Private crops are cached by file digest in build/color_lab/decoded. Input index keys use filename, size and modification time. Delete the ignored index and decoded cache after decoder or crop changes. ZIPs import into build/color_lab/inbox with duplicate byte checks. Debug matching uses capture timestamps within 750 ms and checks the public filename when present. Renamed original.dng fixtures may use a colocated debug folder. DNG aliases are deduplicated by SHA-256. A JPEG association requires the same stem. The 5C sensor IDs were cross-checked against the DNG calibration sets. Never publish private reports or caches to version control.

The original working-tree baseline is stored privately in build/color_lab/baseline.zip, including the tracked patch and app/src/main and app/src/test files. Its manifest also lives in baseline.json. Each run writes source.json. Generated binaries and ablation headers are keyed by compile inputs. The release build does not depend on this directory.

The report and CSVs separate mathematical gates, implementation comparisons, model disagreement and creative rendering. Results.json contains nested numerical tables. Sweep.csv contains 360 directions × 2 axes × 6 lightness levels × 5 chromas × 3 exposure settings. Empty or NaN hue is undefined. Retention and EV exclude near-black denominators in pair metrics. C below 0.002 excludes hue and near-zero reference chroma excludes retention. ΔE00 is restricted to in-gamut pairs. Signed and HDR diagnostics use linear and Oklab quantities. Relative opponent norm in replay is min(2, hypot(R−G,B−G) / max(0.001, length(RGB))). The chart, extension, scenes, signed samples, ramps and XYZ references are in targets.npz. Each sensor fixture uses 128×128 sites, little-endian 16-bit and Android RAW10 containers. Python loads the associated NPZ to inspect each intermediate.

Sensor models use local HONOR DNG metadata in profiles.json, with source hashes and camera IDs 2, 5, 4 and 1. They are approximations using dual matrices and one capture's noise coefficients. They do not model sensor spectral sensitivities. Noise adds scaled Poisson and independent plus correlated Gaussian read terms. Shading, drift and defects are synthetic. Black subtraction, defect coordinates and flat-field reversal are controlled reference operations. The 5C replay uses a 128×128 central ROI and excludes eight border pixels. Auto Hybrid uses a balanced prior and controlled noise inputs. Original hardware grids, detail stages and Android encoding are not reproduced. The offline JPEG boundary uses Pillow. Renders use linear sRGB D65 followed by sRGB transfer. The reference does not invert a BnCam CCM to make raw data.

BabelColor Average reflectance, CIE 1931 2° observer and named illuminants come from Colour 0.4.7 (BSD-3-Clause package, original data attribution retained). Computed XYZ is saved per illuminant. No independent redistribution license is asserted for underlying third-party tables. The single chart image uses D65. Duv variants use a whitepoint perturbation of a Planckian rendering. Extended chart, materials and hue fields are synthetic. The historical AWB pair is illustrative. Measured reference spectra cannot certify absolute phone accuracy without a known scene. See AUDIT.md and the following sources.

- https://github.com/colour-science/colour
- https://www.babelcolor.com/colorchecker-2.htm
- https://www.hajim.rochester.edu/ece/sites/gsharma/ciede2000/

## Task 5E

    python tools/color_lab/run.py --suite sensor-profiles
    python tools/color_lab/run.py --suite colour-transform
    python tools/color_lab/run.py --suite full --archive --out build/color_lab/validated5e
    build/color_lab/env/Scripts/python tools/color_lab/compare5e.py build/color_lab/pre5e build/color_lab/validated5e

The archived 5D results.json and panels.npz in pre5e are needed only for the last command. Both full runs must use the same DNG inventory. The targeted suites use four numeric calibration records from recorded5e.json, without camera images. Host tests use controlled sensor keys, while production requires validated static fingerprints. Additional tests cover incompatible, duplicate and expired keys, WB history isolation, seven invalid static inputs, 5,001 temperatures in both orders, ten AWB scenes, and pre-exposure covariance. For the controlled matrix swap only one frame field changes. ISO and exposure are outside the colour authority function. The ±10 K test evaluates the physical interpolation at fixed WB and fit. The report distinguishes changes of metadata ownership from continuous changes of coefficients.

## Task 5F

Keep the 5E results before changing the display policy. The frozen Shoulder5E.glsl, Color5E.glsl and Tone5E.h are lab inputs only. The native adapter exposes them through CPU.previous. The core warmth counters describe 5E. CPU.render and the live shaders use the current production files.

    python tools/color_lab/run.py --suite rendering
    python tools/color_lab/run.py --suite preview-parity
    python tools/color_lab/run.py --suite regression
    python tools/color_lab/run.py --suite full --archive --out build/color_lab/validated5f

The entry points warm-recovery, hue-continuity, gamut-occupancy, highlight-colour, shadow-reliability and jpeg-transfer share the same synthetic rendering battery so that a local adjustment is evaluated against the other criteria. The suite rendering also includes Vulkan preview parity. The codec uses opencv-python-headless in the lab environment or the local build/color_lab/codec overlay. CLI arguments below are relative to the repository root. Replace the interpreter path as appropriate on other platforms.

    build/color_lab/env/Scripts/python tools/color_lab/photos5f.py build/color_lab/pre5f build/color_lab/validated5f
    build/color_lab/env/Scripts/python tools/color_lab/detail5f.py build/color_lab/validated5f
    build/color_lab/env/Scripts/python tools/color_lab/bench5f.py build/color_lab/pre5f build/color_lab/validated5f
    build/color_lab/env/Scripts/python tools/color_lab/report5f.py build/color_lab/pre5f build/color_lab/validated5f build/color_lab/release5f

These four postprocessing commands describe this particular paired release. Run them after the full lab, the arm64 debug build and the focused JVM tests. The visual comparison needs the original private captures, image pairs and cache. The GPU timing needs the two 5E SPIR-V files under pre5f. The report checks all 912 paired hashes, calibration and render inputs against pre5f/results.json, reads the JVM XML and checks compiled shader inclusion in the APK. The ordinary regression suite needs none of those private captures or previous build outputs. The optional near5f host binary records the discarded narrower pale-highlight blend for the comparison only. Rebuild that binary from the same host adapter with the shoulder's evidence ramp at 0.14 to 0.30. It never replaces the 5E reference.

Inspect phase5f.colouredNoise as well as phase5f.noise. Recovered bright signal can have much higher absolute opponent RMS than the desaturated baseline. The additional test records the absolute cost, signal and normalized noise separately. A pass of the regression checks alone does not establish a universal 5% bound. The fixture at white lacks a stable opponent signal for normalization.

## 5G exposure, metering and local recovery

Run from the root using the lab environment. The metering, exposure-temporal, highlight-stability and exposure-noise suite names run the same integrated exposure-control suite.

    python tools/color_lab/run.py --suite exposure-control --out build/color_lab/5g
    python tools/color_lab/run.py --suite regression --out build/color_lab/5g/regression
    python tools/color_lab/support_check.py path/to/photos.zip

ExposureProbe.kt compiles with production Kotlin. The output probe.csv uses S for the legacy scalar fallback sweep, M for rectangles, F for flicker allocations and T for time series. T fields are scene, closed, fps, delay in frames, index, ns, ISO, request product, target product, highlight EV, spatial EV, near clip, subject signal, predicted subject and shadow SNR, and shadow channel-difference deviation. The 8-second simulations use a fixed radiance scene with an event between seconds 2 and 5. The closed loop regenerates sensor data at delayed exposure. It cannot model vendor HAL metering. results.json includes measured steps, settled response, guide isolation, full FLLF response and control interactions. Historical formulas are specific to the original 5D threshold fixture.

The native regression covers synthetic shadow noise, full saturation, motion and packed RAW10. support_check.py reads local DNG anchors from one or more ZIPs and prints JSON for simulated short and long exposures. The simulated frames cannot restore information absent in the source. Real device captures remain necessary to measure alignment, latency and visual quality.
