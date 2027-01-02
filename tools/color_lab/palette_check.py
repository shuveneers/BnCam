"""Production RAW colour, HDR and foliage guards at both requested Tone positions."""
import numpy as np


def check(cpu, gpu):
    Y = np.array([.2126, .7152, .0722])  # photoY in Photographic.glsl
    chart = np.array([[.35, .038, .049], [.09, .225, .067], [.105, .13, .052],
                      [.47, .146, .045], [.13, .081, .244], [.36, .12, .27]])
    sky = np.array([[1.08, 1.26, 1.4], [1.48, 1.7, 1.94], [1.4]*3])
    cases = np.vstack([chart, sky])
    results = {}
    for reserve in (0., .5, 1.):
        # Include deep blue primaries, pastel highlights, and near-neutral HDR.
        rays = np.random.default_rng(59).uniform(.02, 1, (512, 3))
        ramps = rays[:, None, :] * np.linspace(.001, 4., 512)[None, :, None]
        for strength in (.5, 1., 1.15):
            args = dict(tone=strength, sigma=.014, res=reserve)
            out = cpu.render(ramps, **args)[..., 18:21]
            decline = np.max(np.maximum.accumulate(out, axis=1)-out)
            assert np.isfinite(out).all() and out.min() >= 0 and out.max() <= 1
            assert decline < 2e-6, (reserve, strength, decline)
            ref = cpu.render(cases, **args)
            rgb = gpu.tone(np.tile(cases, (16, 1, 1)), **args)[0]
            assert np.max(abs(rgb-ref[:, 18:21])) < 2e-6
            # The colour correction must keep the original scalar tone placement.
            data = ref[:, 12:15]
            lo, hi = data.min(1), data.max(1)
            endpoints = np.repeat(np.r_[lo, hi][:, None], 3, 1)
            lower, upper = np.split(cpu.render(endpoints, flags=1, **args)[:, 18], 2)
            target = lower+(upper-lower)*((data@Y)-lo)/np.maximum(hi-lo, 1e-8)
            assert np.max(abs(rgb@Y-target)) < 2e-6
            assert np.ptp(rgb[-1]) < 1e-6 and np.all(np.diff(rgb[-3:-1], axis=1) > 0)
            if reserve == 0:
                encoded = gpu.publish(np.tile(rgb, (16, 1, 1)))[0].astype(float)
                sat = np.ptp(encoded[:6], axis=1)/encoded[:6].max(1)
                assert sat.mean() > .485
                assert encoded[-3, 2]-encoded[-3, 0] >= 9
                results[str(strength)] = dict(saturation=float(sat.mean()), sky=encoded[-3:].tolist())

    # Known optical attenuation. Judge recovery against the clean signal,
    # including noise, not just against the gradient energy of the output.
    y, x = np.indices((256, 256))
    wave = .022*np.cos(.92*x+.5*np.sin(.8*y))+.013*np.cos(1.13*y+.58*x)
    rng = np.random.default_rng(8149)
    variance = .003**2
    def render(a):
        return gpu.sensor(np.repeat(a[..., None], 3, 2), luma=True,
                          cov=[variance, 2*variance, 2*variance, 0])[8:-8, 8:-8, 1]
    src = .14+.8*wave+rng.normal(size=x.shape)*.003
    truth = (.14+wave)[8:-8, 8:-8]
    rms = lambda a: float(np.sqrt(np.mean(a*a)))
    residual = rms(render(src)-truth)/rms(src[8:-8, 8:-8]-truth)
    flat = render(.14+rng.normal(size=x.shape)*.003).std()/.003
    assert residual < .96 and flat < .50, (residual, flat)
    for pattern in (.14+.32*(x>128), .14+.04*((x+y) % 2)):
        assert np.max(abs(render(pattern)-pattern[8:-8, 8:-8])) < 2e-5
    results.update(textureErrorRatio=residual, flatNoiseRatio=float(flat))
    return results
