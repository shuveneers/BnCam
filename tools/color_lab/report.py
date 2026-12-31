"""Static, self-contained sRGB report. No external scripts, fonts or images."""
import base64, json,io,sys
from pathlib import Path
from html import escape as esc
import numpy as np
from PIL import Image,ImageCms
import reference as r

CSS="""
:root{--ink:#172e35;--muted:#4b606a;--line:#d1dcda;--accent:#007568}
*{box-sizing:border-box}body{margin:0;color:var(--ink);background:#f4f6f3;font:16px/1.53 system-ui,sans-serif}
header{background:#102f36;color:#fff;padding:42px max(5%,(100vw - 1140px)/2)}
header p{max-width:780px;color:#cbdedc}h1{font-size:clamp(34px,5vw,62px);line-height:1.04;margin:17px 0;letter-spacing:-.045em}
h2{font-size:27px;line-height:1.2;margin:.4em 0;letter-spacing:-.03em}h3{font-size:18px;margin:20px 0 7px}
small,.small,figcaption{font-size:13px;color:var(--muted)}header small{color:#8edfc8}
nav{display:flex;gap:25px;padding:13px max(5%,(100vw - 1140px)/2);background:white;overflow:auto;white-space:nowrap;border-bottom:1px solid var(--line)}
a{color:var(--accent);font-weight:600;text-decoration:none}a:hover{text-decoration:underline}
main{width:min(1140px,93%);margin:0 auto 60px}section{background:white;border:1px solid var(--line);border-radius:12px;margin:22px 0;padding:clamp(15px,3vw,34px)}
.label{font-size:12px;font-weight:700;letter-spacing:.13em;color:var(--accent);text-transform:uppercase}
.stats,.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,224px),1fr));gap:15px;margin-top:22px}
.stat{padding:15px;background:#1f444a;border-top:3px solid #6acbb4;border-radius:4px}.stat b{display:block;font-size:26px;line-height:1.3}
.stat span{font-size:13px;color:#d7e9e5}article{padding:12px 18px;background:#f2f6f5;border-left:4px solid #007568;margin:17px 0}
article h3{margin:0}article p{margin:7px 0}.scroll{overflow:auto;max-height:510px;margin:16px 0}table{width:100%;border-collapse:collapse;font:13px/1.45 system-ui;font-variant-numeric:tabular-nums}
th,td{text-align:right;padding:8px 10px;white-space:nowrap;border-bottom:1px solid #e1e9e8}
th{position:sticky;top:0;background:#e6efed;color:#254749;z-index:1}th:first-child,td:first-child{text-align:left}
tr:hover td{background:#f3f6f6}code,pre{font:13px/1.55 ui-monospace,Consolas,monospace;overflow-wrap:anywhere}pre{white-space:pre-wrap;background:#eaf1f0;padding:12px}
details{border-top:1px solid var(--line);margin-top:12px;padding:12px 0}summary{cursor:pointer;color:#006b60;font-weight:650}
figure{margin:8px 0 14px;min-width:0}figure img,svg{display:block;width:100%;max-width:100%;height:auto}figcaption{margin-top:6px}
.palette{display:grid;grid-template-columns:repeat(6,1fr);gap:3px}.palette div{aspect-ratio:1.2;border:1px solid #0001}
.chart{color:#506873;font-size:12px}.legend{display:flex;gap:15px;flex-wrap:wrap;font-size:13px}.heat{image-rendering:pixelated;height:190px}
.scale{height:10px;margin:4px 0;background:linear-gradient(to right,#1a5496,#f3f4ed,#bf481e)}
select,button{padding:7px 14px;border:1px solid #85a6a4;background:white;border-radius:6px;color:#125b54;margin:4px;cursor:pointer}
@media print{body{background:white}section,article,figure{break-inside:avoid}.scroll{max-height:none;overflow:visible}nav,button,select{display:none}header{color:#14363a;background:white}header p,header small{color:#25565b}}
"""
def fmt(x):
    if x is None:return '—'
    if isinstance(x,list):return ', '.join(map(fmt,x))
    if isinstance(x,float):return f'{x:.5g}'
    return str(x)
def table(rows,fields):
    keys=fields.split() if isinstance(fields,str) else fields
    return '<div class="scroll"><table><thead><tr>'+''.join('<th>'+esc(k)+'</th>' for k in keys)+'</tr></thead><tbody>'+''.join(
        '<tr>'+''.join('<td>'+esc(fmt(row.get(k)))+'</td>' for k in keys)+'</tr>' for row in rows)+'</tbody></table></div>'
def details(title,body):return '<details><summary>'+esc(title)+'</summary>'+body+'</details>'
def fig(a,caption,cls=''):
    buf=io.BytesIO()
    prof=ImageCms.ImageCmsProfile(ImageCms.createProfile('sRGB')).tobytes()
    Image.fromarray(a.astype('uint8')).save(buf,format='PNG',icc_profile=prof)
    return '<figure><img alt="'+esc(caption)+'" class="'+cls+'" src="data:image/png;base64,'+base64.b64encode(buf.getvalue()).decode()+'"><figcaption>'+esc(caption)+'</figcaption></figure>'
def palette(a,s):
    return '<figure><div class="palette">'+''.join(f'<div title="{i+1} · {p.tolist()}" style="background:rgb({p[0]},{p[1]},{p[2]})"></div>' for i,p in enumerate(a))+'</div><figcaption>'+esc(s)+'</figcaption></figure>'
def plot(title,x,series,low=None,high=None):
    x=np.array(x)
    lo=min(min(v) for v in series.values()) if low is None else low
    hi=max(max(v) for v in series.values()) if high is None else high
    if hi==lo:hi=lo+1e-6
    s=f'<figure><h3>{esc(title)}</h3><svg viewBox="0 0 532 230" role="img" aria-label="{esc(title)}" class="chart">'
    for i in range(5):
        y=190-i*43
        s+=f'<path d="M56 {y}h454" stroke="#d4dfdc"/><text x="50" y="{y+4}" text-anchor="end">{lo+(hi-lo)*i/4:.3g}</text>'
        s+=f'<text x="{56+i*113.5}" y="214" text-anchor="middle">{x.min()+(x.max()-x.min())*i/4:.3g}</text>'
    leg=''
    for (name,values),color in zip(series.items(),['#00756b','#d05319','#33499a','#973e7a']):
        pts=' '.join(f'{56+454*(a-x.min())/max(x.max()-x.min(),1e-9):.3f},{190-172*(b-lo)/(hi-lo):.3f}' for a,b in zip(x,values))
        s+=f'<polyline points="{pts}" fill="none" stroke="{color}" stroke-width="2.3" stroke-linejoin="round"/>'
        leg+=f'<span style="color:{color}">━ {esc(name)}</span>'
    return s+'</svg><div class="legend">'+leg+'</div></figure>'
def heatplots(out):
    vals=np.loadtxt(out/'sweep.csv',delimiter=',',skiprows=1)
    s='<p>Use the controls to compare all 360 Oklch hues. Each group of five rows increases C from 0.012 to 0.18 at a single lightness. From top to bottom the six groups use L or ∛Y of 0.16, 0.35, 0.55, 0.72, 0.86 and 0.95. Dark cells fall outside the reference gamut or lack a stable hue.</p>'
    s+='<select id="angle" aria-label="Comparison" onchange="changeHeat()">'
    imgs=[]
    for axis in (0,1):
        for ev in (0,-1,1):
            ident=f'g{axis}_{ev}'
            s+=f'<option value="{ident}">Fixed {"Y" if axis else "L"} · {ev:+d} EV</option>'
            b=vals[(vals[:,0]==axis)&(vals[:,3]==ev)]
            panes=''
            for index,centre,half,title in [(7,1,.5,'Chroma ratio · 0.5 / 1.0 / 1.5'),(8,0,6,'Hue shift · −6° / 0° / +6°')]:
                z=b[:,index].reshape(30,360)
                x=np.clip((z-centre)/half,-1,1)
                colors=np.stack([np.interp(x,[-1,0,1],p) for p in ([26,243,191],[84,244,72],[150,237,30])],2)
                colors[(b[:,5].reshape(z.shape)==0)|~np.isfinite(z)]=[33,46,54]
                panes+='<div>'+fig(colors,'0°  →  90°  →  180°  →  270°  →  359°','heat')+'<div class="scale"></div>'+title+'</div>'
            hide=' hidden' if imgs else ''
            imgs.append(f'<div class="maps" id="{ident}"{hide}><div class="grid">{panes}</div></div>')
    return s+'</select>'+''.join(imgs)+"""<script>function changeHeat(){for(let v of document.querySelectorAll('.maps'))v.hidden=v.id!==document.querySelector('#angle').value}</script>"""

def findings(d):
    entries=[]
    def add(rank,kind,scope,mechanism,impact,nextstep,test):
        entries.append(dict(priority=rank,classification=kind,scope=scope,mechanism=mechanism,measurement=impact,action=nextstep,gate=test))
    if 'highlights' in d:
        h=d['highlights']
        t={q['area']:q for q in h['thresholds']}
        add('1 · High','Manual fallback has two discontinuities','All sensors on manual RAW fallback only · DefaultRawMeteringArchitecture.kt / highlightPenaltyEv and DefaultRawShutterManualFallbackPolicy.kt / adapt',
            'The target incurs a minimum 0.35 EV penalty at 0.5% near-clipping. At 5%, the controller changes gain and step limit even when median luminance is on target.',
            f"First correction at 4.9999% and 5% was {t[.049999]['step']:.3f} and {t[.05]['step']:.3f} EV. At the 0.5% target, a 4.5% grey patch changed by {t[.005]['neutralEV']:.2f} EV and by {t[.005]['blackEV']:.2f} EV with Black Point +0.60.",
            '5E · Verify route telemetry first. Test a continuous penalty onset and a continuous attack limit with exposure-product and flicker constraints.',
            'highlights · bracket both cutoffs with constant meter input. Retain the unchanged-background check.')
    if 'matrices' in d:
        rows=[x for x in d['matrices']['fallback'] if not x.get('rejected')]
        if rows:
            assert max(x['greyDE00'] for x in rows)<.1
            assert not any(x['wrongOnlyAccepted'] for x in d['profiles']['sensors'])
    if 'warm' in d:
        a,b=[x for x in d['warm']['summary'] if x['axis']=='L' and not x['EV']]
        add('4 · Rendering','Matched hue groups after reconstruction','Shared RAW display · RawBaselineColor.glsl / rawSceneColorGain and RawShoulder.glsl / rawOpponentGain',
            'One noise confidence gate controls enhancement. The shoulder uses bounded opponent transport with a near-white transition.',
            f"At equal L and C, warm retention averaged {100*a['retention']:.2f}% and cool {100*b['retention']:.2f}%. Gain never fell below unity on the cube.",
            'Monitor hue continuity, bright colour and matched luminance.',
            'warm-colours and gamut · repeat equal-Y, equal-L, signed and HDR sweeps.')
    if d.get('parity'):
        p=d['parity']
        worst=max(x['maxCodes'] for x in p if x['noise']=='profile' and 'forced' not in x['control'])
        add('5 · Rendering','Preview and still noise inputs differ','Four sensor fixtures · raw_preview_image.comp / renderPass and IspCore.cpp / baselineSigma',
            'Preview projects the available per-channel shot and read terms onto two opponent axes with local green as signal. Still uses one propagated opponent covariance estimate. The two paths also quantize sRGB differently.',
            f"Profile-noise fixtures differed by up to {worst:.0f} codes at matched scene RGB. The still covariance is a one-tile approximation.",
            'Check the projected estimate on device.',
            'preview-parity · compare against fixed sigma, repeat profile and dark patches.')
    return entries
def generate(out):
    d=json.loads((out/'results.json').read_text(encoding='utf-8'))
    c=d['core']
    issues=findings(d)
    (out/'findings.json').write_text(json.dumps(issues,indent=2,ensure_ascii=False),encoding='utf-8')
    panels=np.load(out/'panels.npz')
    tr=np.load(out/'response.npz')
    sections=[]
    def section(tag,heading,subtitle,body):
        sections.append((tag,heading,f'<section id="{tag}"><div class="label">{subtitle}</div><h2>{heading}</h2>{body}</section>'))
    if issues:
        s='<p>Highest priority goes to observed changes in executed code. A causal link to a particular photograph requires evidence that the route was active.</p>'
        for row in issues:
            s+=f"""<article><div class="label">{row['priority']}</div><h3>{row['classification']}</h3>
            <p class="small">{row['scope']}</p><p>{row['mechanism']}</p><p><strong>{row['measurement']}</strong></p>
            <p>{row['action']}</p><p class="small">Regression · {row['gate']}</p></article>"""
        section('findings','Findings','Decision order · 5E to 5G',s)
    s='<div class="grid">'+''.join(palette(panels[k],caption) for k,caption in [('original','D65 spectral reference · sRGB display'),('rendered','BnCam shared display · σ 0.01'),('difference','Absolute encoded difference ×5')])+'</div>'
    s+='<p>24-patch measured average reflectance from BabelColor, integrated with CIE 1931 2° functions at 5 nm. Colours are clipped for HTML display only. Hover to inspect RGB codes. The 140+ patch extension is synthetic.</p>'
    s+='<div class="grid">'+plot('Neutral response · linear light',tr['linear'][:257],{k:tr[k][:257] for k in ['neutral','white','black']},0,1)
    s+=plot('Shoulder · extended linear input',tr['linear'],{k:tr[k] for k in ['neutral','reserve']},0,1)+'</div>'
    s+='<div class="grid">'+plot('Neutral axis · max minus min',tr['linear'][:257],{k:tr[k+'Spread'][:257] for k in ['neutral','white','black']},0,1e-6)
    if (out/'occupancy.npz').exists():
        occ=np.load(out/'occupancy.npz')
        s+=plot('Gamut occupancy · count by RGB span',occ['x'],{k:occ[k] for k in ['input','rendered']},0)
    s+=f"""</div><p>White Point +0.39 moves 18% grey to {c['midGrey']:.4f} linear. Black Point is +0.60, reserve is 1, all other changes isolated. Oklab convex-hull volume changed from {c['inputVolume']:.5f} to {c['outputVolume']:.5f} on the 17³ cube. Volume describes rendering only.</p>"""
    section('response','Display response','Independent reference and shared C++',s)
    if 'warm' in d:
        s=f"""<p>{c['affected']} samples received a smaller lift in the frozen 5E control. The largest relative change was {c['maxLoss']*100:.3f}% at linear {fmt(c['worst'])}. The retired limit multiplied enhancement weight by <code>1 − 0.42 × warmth</code>. It changes neither blue gain nor white balance.</p>"""
        s+=heatplots(out)
        s+='<h3>Paired warm and cool directions</h3><p>Hues 20–109° are paired with 200–289° at equal Oklab C and L or equal C and Y. Both samples must be in gamut before the EV change. Retention is output C divided by exposed input C. Release isolates removal of the warmth gate in 5E. Headroom compares the shoulder with a feasible linear opponent vector at the same output Y.</p>'
        s+=table(d['warm']['summary'],'axis EV group n retention absHue gain releaseC headroomC')
        samples=[]
        for a,b,k in zip(c['swatches'],c['display'],c['factors']):
            a,b=np.array(a),np.array(b)
            feasible=r.linear_bound(a[None,:],np.array([b@r.Y]))[0]
            samples.append(dict(input=a.tolist(),opponent=k,final=b.tolist(),retention=r.chroma(r.ok(b))/r.chroma(r.ok(a)),feasibleC=r.chroma(r.ok(feasible)),outputC=r.chroma(r.ok(b))))
        s+='<h3>Isolated shoulder versus full neutral display</h3>'+table(samples,'input opponent final retention feasibleC outputC')
        s+='<p>Bright yellow leaves feasible chroma in the RGB cube. The alternative changes peak roll-off and perceptual hue. These measurements do not establish preference. Opponent gain scales linear deviations.</p>'
        s+='<h3>One-change experiments</h3><p>Output minus baseline. Neutral display at σ 0.01. The feasible comparison starts after the shoulder, forced saturation starts at +0.7 native, FLLF uses a synthetic TV and edge tests start at the independent edge target.</p>'
        s+=table(d['ablations'],'name n absY dC hueMAE retention okDistance maxAbs')
        section('warm','Warm colours','Photographic rendering · 64,800 sweep rows',s)
    if 'highlights' in d:
        q=d['highlights']
        a=q['thresholds']
        x=[v['area']*100 for v in a[:10]]
        s='<p>Constant meter, initial ISO 50 at 20 ms, ceiling 25 ms. Each point starts at the same exposure. The horizontal axis is the fraction of sensor-green histogram samples ≥0.985, in percent. Percent area and measured clipping can differ.</p>'
        s+='<div class="grid">'+plot('Target and first update · EV',x,{'target':[-v['penalty'] for v in a[:10]],'first update':[v['step'] for v in a[:10]]},-2,.1)
        s+=plot('4.5% grey at target exposure · sRGB code',x,{k:[v[k] for v in a[:10]] for k in ['neutral','black','white']},0,75)+'</div>'
        s+=table(a,'area penalty target step ns iso neutral black white')
        if q['cases']:
            cases=q['cases']
            s+=f"""<h3>Frozen acquisition</h3><p>Across {len(cases)} scenes the largest absolute background movement was {max(abs(z['previewEV']) for z in cases):.4g} EV for preview and {max(abs(z['localEV']) for z in cases):.4g} EV with capture FLLF policy. The region was x,y ∈ [12,36). Exposure, WB, profiles and background pixels were fixed.</p>"""
            s+='<p>Each disk has controlled coverage on a 256² field. Preview uses a clipped mosaic and a stride-8 green histogram. Still receives extended scene RGB, dense statistics, zero ramp support and a fixed noise assumption. Kotlin receives the real synthetic histogram and near-clip fraction. Its median is scaled to the corresponding zero-highlight set point. Standard Camera2 AE remains outside this model.</p>'
            s+=table([v for v in cases if v['kind']=='white'],'kind area rawClip previewReserve reserve previewEV stillEV localEV stepEV')
            s+=details('All highlight scenes',table(cases,'kind area rawClip observed previewEV stillEV localEV peakLocal targetPenalty stepEV'))
        section('highlights','Highlights','Acquisition and display tested separately',s)
# Separate ownership, sensor and capture panels.
    if 'matrices' in d:
        m=d['matrices']
        s=f"""<p>Native Bradford versus float64 across 37 whites had maximum coefficient error {d['profiles']['bradfordMax']:.3g}. The Kotlin D50 output matrix differed by {m['bradfordMax']:.3g} from Bradford and {m['cat16Max']:.3g} from CAT16. No additional adaptation is applied to a direct Camera2 matrix.</p>"""
        if m.get('gpuMaxError'):
            s+='<h3>Asymmetric test · maximum channel error</h3>'+table([m['gpuMaxError']],list(m['gpuMaxError']))
            s+=f"<p>Identity HueSatMap max error was {m['identityHSM']:.3g}. A synthetic +5° RIMM rotation changed Oklab hue by {m['plus5HSM']['hueMAE']:.3g}° on average.</p>"
        s+='<h3>Static fallback against compensated reference</h3>'+table(m['fallback'],'sensor index fallbackWhite pairedWhite whiteUV greyDE00')
        s+='<h3>Native profile and identity probes</h3>'+table(d['profiles']['sensors'],'sensor camera matched weightFirst condition pcsError collisionRejected wrongOnlyAccepted')
        s+='<p>History ownership in order for exact, compatible, wrong sensor, changed generation, expired, flash and absent input was '+esc(', '.join(m['kotlin']['owner']))+'.</p>'
        s+=details('Transform audit',esc((Path(__file__).parent/'AUDIT.md').read_text(encoding='utf8')).replace('\n','<br>'))
        s+=details('Matrix sensor relighting · model disagreement only',table(d['relighting'],'sensor light known scene sceneAuthority fitReady profileKelvin kelvin inGamutDE00'))
        section('matrices','Matrix audit','Kotlin · native C++ · Vulkan where available',s)
    if 'awb' in d:
        s='<p>Exact, recent, gains-only and explicit owners keep their supplied gains. Scene fallback starts at unity. Synthetic walls, diverse tiles and two-colour mixtures test authority separately from illuminant accuracy.</p>'
        s+=table(d['awb']['cases'],'scene owner prior unowned authority final chroma')
        s+='<p>The earlier discontinuity DNGs were unavailable. Reusing the historical gain pair on an illustrative patch cannot reconstruct that earlier scene. The supplied 5C logs and present-day ownership code are evaluated separately.</p>'
        section('awb','White balance','Authority and ambiguity',s)
    if 'trace' in d:
        trc=d['trace']
        s='<p>A seeded textile passes through an identity sensor. CFA samples have no display colour coordinates. After demosaicing this ideal sensor is linear sRGB. Encoded values are decoded for colour measurements. Means are spatial, L and C are Oklab, h uses mean colour. Bounds count pixels touching either endpoint, including legitimate black.</p>'
        s+=fig(panels['spatial'],'Reference · demosaic · filtered · White Point +0.39 · JPEG · absolute encoded difference ×6')
        s+=table(trc['rows'],'stage executed method output Y L C h negative atBounds inGamut')
        s+=f"""<p>Edge contrast was {trc['edgeBefore']:.5f} before and {trc['edgeAfter']:.5f} after physical filtering. Residual RMS proxy ratio was {trc['noiseRatio']:.4f}. JPEG round trip mean absolute linear Y change was {trc['jpeg']['absY']:.5f}. The physical steps use a controlled uniform covariance tile. JPEG uses Pillow Q98 4:2:0 after the publication boundary.</p>"""
        s+=details('Sensor and packing tests',table(d['sensor'],'sensor estimated observed ratio packedError cameraResidual interiorBilinearError packedPreview'))
        section('stages','Stage measurements','Domain-aware trace',s)
    if d.get('parity'):
        p=d['parity']
        normal=[v for v in p if 'forced' not in v['control'] and v['noise']!='profile']
        s=f"""<p>The maximum matched-noise difference was {max(v['maxCodes'] for v in normal):.2f} codes. A lab-only preview shader copy taps pre-tone RGB. Its output was bit-identical to the unmodified buffer shader. The still shader receives that tap. The raw-to-end column also includes different demosaicers. Comparisons use 40 tile centres per case with FLLF bypassed.</p>
        <p>PROFILE_SATURATION_ENABLED is false. Both routes receive zero for a UI saturation change. Forcing a native value outside the normal route exposes a dormant discrepancy up to {max(v['maxCodes'] for v in p):.0f} codes because only the still shader reads that field. This cannot explain current default RAW versus YUV appearance.</p>"""
        s+=table(p,'sensor noise control sigma previewSigma signedInputError maxCodes rawToEndMax maeCodes inGamutDE00')
        section('preview','Preview and still','Matched scene input versus raw-to-end',s)
    if 'replay' in d:
        q=d['replay']
        rows=q['rows']
        recent=[v for v in rows if '20261228_21' in v.get('id','')]
        s=f"""<p>Found {q['fileCount']} files, replayed {len(rows)} distinct DNGs, paired {sum(bool(v['debug']) for v in rows)} debug records and {sum(v['pairedJpeg'] for v in rows)} JPEGs. Failures · {len(q['failed'])}. Centre 128² crop, 8-pixel measurement guard, raw orientation for metrics. LibRaw uses linear camera colour and unit gains. The independent demosaic uses bilinear interpolation. Both use matched WB, matrix, exposure, neutral profile and display in the visual comparison.</p>"""
        if recent:
            s+='<h3>Supplied 5C pairs</h3>'
            view=[]
            for v in recent:
                info=v['debug']
                view.append(dict(id=v['id'],camera=info.get('camera'),dt=info.get('dt'),authority=info.get('Phase7Awb Data Authority'),
                                 profileWeight=v['nativeProfileWeight'],weightError=v['loggedWeightError'],scene=v['exactChroma'],dngOnly=v['matrixOnlyChroma'],display=v['displayChroma'],cropMAE=v.get('previewVsCropCodes')))
            s+=table(view,'id camera dt authority profileWeight weightError scene dngOnly display cropMAE')
            s+='<p>Scene, DNG only and display report the mean relative opponent norm. Crop MAE is in 8-bit codes and includes demosaic and noise differences. Read the authority column alongside profile weight to distinguish gains and matrix selection.</p>'
        s+='<p>Native selection is tested with a single matching profile per DNG. The complete historical registry, spatial lens and noise fields, capture detail, censoring provenance, global frame state and Android codec are unavailable in this replay. The real JPEG is a contextual centre crop only. Do not treat its pixels as registered ground truth.</p>'
        for key in panels.files:
            if key.startswith('IMG_BNC'):
                item=fig(panels[key],key+' · bilinear · LibRaw · independent DNG matrix on native demosaic · BnCam · encoded difference ×4 · camera JPEG if present')
                s+=item if '20261228' in key else details(key,item)
        s+=details('All replay metrics · linear MAE and chroma',table(rows,'sensor source cameraLibRawMAE linearMathMAE gpuCpuMAE activeVsFrame exactChroma displayChroma sha256'))
        section('captures','Capture replay','Private local crop comparisons',s)
# Provenance.
    s=f"""<p>ΔE00 checked against {d['de00']['pairs']} published pairs. Maximum absolute error {d['de00']['maxError']:.3g}. All chromatic adaptation tests use XYZ with Y = 1. Duv is measured in CIE 1960 uv, positive above the Planckian locus. The Duv perturbations are adapted whitepoints, not measured spectra.</p>"""
    s+=details('Illuminants and white mapping residuals',table(d['lights'],'light kelvin duv xy uv residual bradfordCat16DeltaE'))
    if c.get('parity'):
        s+='<h3>CPU versus unmodified resident tone shader</h3>'+table(c['parity'],'settings maxAbs meanAbs byteError halfInput')
        s+='<p>halfInput measures float16 rounding of the inputs followed by float32 shader execution. byteError compares packed output to the production LUT. Non-finite, negative and extended samples include a non-workgroup-aligned frame. GPU execution used storage buffers. Android surfaces, fences, JNI calls and proprietary HAL behaviour were not executed.</p>'
    s+='<p>References include <a href="https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics">Android characteristics</a>, <a href="https://developer.android.com/reference/android/hardware/camera2/CaptureResult">capture results</a>, <a href="https://www.adobe.com/uk/support/downloads/dng/dng_sdk.html">Adobe DNG chapter 6</a>, <a href="https://www.hajim.rochester.edu/ece/sites/gsharma/ciede2000/">Sharma et al.</a> and <a href="https://github.com/colour-science/colour">Colour 0.4.7</a> (BSD-3-Clause). Chart source is BabelColor Average via Colour. Original dataset rights remain with their respective owners. No external files are fetched to render this page.</p>'
    s+=f'<pre>Git base {d["git"]} plus working files\nSource manifest SHA-256 {d["manifest"]}\nPython {d["python"]} · LibRaw {fmt(d["libraw"])}\n{esc(str(d["shaders"]))}\n'+esc('\n'.join(d['versions']))+'</pre>'
    section('methods','Verification','Numerical checks and limits',s)
    stats=[('4,913','linear RGB samples'),(str(c['affected']),'5E limited gains'),(f"{100*c['maxLoss']:.2f}%",'5E max gain reduction'),(str(len(d['replay']['rows'])) if 'replay' in d else '37','DNG replays' if 'replay' in d else 'illuminant variants')]
    header='<small>BNCAM &nbsp; / &nbsp; 5F &nbsp; / &nbsp; '+esc(d['suite'].upper())+'</small><h1>RAW colour laboratory</h1><p>'+esc(d['device'])+' · '+esc(d['git'][:7])+' + working tree · Offline measurements</p>'
    header+='<div class="stats">'+''.join(f'<div class="stat"><b>{v}</b><span>{label}</span></div>' for v,label in stats)+'</div>'
    nav=''.join(f'<a href="#{tag}">{name}</a>' for tag,name,_ in sections)
    page='<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>BnCam · RAW colour laboratory</title><style>'+CSS+'</style><body><header>'+header+'</header><nav>'+nav+'</nav><main>'+''.join(v for _,_,v in sections)+'</main></body></html>'
    (out/'report.html').write_text(page,encoding='utf-8')

if __name__=='__main__':generate(Path(sys.argv[1]))
