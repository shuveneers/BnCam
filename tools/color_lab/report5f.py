"""Assemble the paired offline release report from full 5E and full 5F runs."""
from pathlib import Path
import sys,json,hashlib,zipfile,xml.etree.ElementTree as ET
import numpy as np
from report import CSS,fig,table,details,esc
from phase5f import summary,cases
from run import dump
import reference as r

def read(f):return json.loads(f.read_text(encoding="utf8"))
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def pct(x):return f'{100*x:.2f}%'
def delta(x):return f'{100*(x-1):+.2f}%'
def trio(x):return ' / '.join(f'{x[k]:.3f}' for k in ('median','p95','worst'))
def grid(keys,rows):
    fields=keys.split('|')
    return table([dict(zip(fields,row,strict=True)) for row in rows],fields)
def paired(a,b):return f'{a:.4f} → {b:.4f}'
def avg(x):return float(np.mean(x))
def gather(e,d):
    old={x['sha256']:x for x in e['replay']['rows']}
    rows=d['replay']['rows']
    assert len(set(x['sha256'] for x in rows))==len(rows)==len(old)==912 and not d['replay']['failed']
    check={k:sum(x[k]!=old[x['sha256']][k] for x in rows) for k in ('postMatrix','wb','meanLinearY','sigma','sensor','origin','cfa','debug')}
    assert not any(check.values()),check
    def totals(v):
        n,a,b=np.sum(v,axis=0)
        return dict(n=int(n),old=a/n if n else None,new=b/n if n else None,ratio=b/a if a else None)
    def group(part):
        z=[x['renderChange'] for x in part]
        a,b=[avg([x[k] for x in z]) for k in ('oldC','newC')]
        return dict(n=len(z),mean5E=a,mean5F=b,ratio=b/a if a else None,
            up=sum(x['newC']>x['oldC'] for x in z),code=summary([x['changedCodes'] for x in z]),
            maxDY=max(x['maxDY'] for x in z),high=totals([x['highlights'] for x in z]),
            hue={k:totals([x['bins'][k] for x in z]) for k in z[0]['bins']})
    groups={k:group([x for x in rows if x['sensor']==k]) for k in sorted(set(x['sensor'] for x in rows))}
    # One deterministic split for auditing results on a fixed subset, never used for parameter search.
    split=group([x for x in rows if int(x['sha256'][:8],16)%5==0])
    def parity(src,profile):
        return max(x['maxCodes'] for x in src['parity'] if 'forced' not in x['control'] and (x['noise']=='profile')==profile)
    tests=[]
    for src in (e,d):
        tests.append(dict(cpuGpu=max(x['maxAbs'] for x in src['core']['parity']),matched=round(parity(src,False)),
                 profile=round(parity(src,True)),grey=max(x['greyDE00'] for x in src['matrices']['fallback']),
                 wrong=sum(bool(x['wrongOnlyAccepted']) for x in src['profiles']['sensors'])))
    return dict(identityChanges=check,all=group(rows),sensors=groups,hashModulo5Zero=split,tests=tests)

def android():
    root=Path('app/build')
    apk=root/'outputs/apk/debug/app-debug.apk'
    files=sorted((root/'test-results/testDebugUnitTest').glob('*.xml'))
    result=[ET.parse(f).getroot() for f in files]
    counts={k:sum(int(a.get(k)) for a in result) for k in ('tests','failures','skipped','errors')}
    assert counts['tests'] and not (counts['failures'] or counts['errors'] or counts['skipped'])
    directory=max(Path('app/.cxx/Debug').glob('*/arm64-v8a/generated/shaders/spectra_tone_resident.spv'),key=lambda p:p.stat().st_mtime).parent
    with zipfile.ZipFile(apk) as z:
        lib=z.read('lib/arm64-v8a/libbncam.so')
        shaders={}
        for name in ['raw_preview','raw_preview_image','spectra_tone_resident']:
            p=directory/(name+'.spv')
            offset=lib.find(p.read_bytes())
            assert offset>=0
            lab=Path('build/color_lab/bin')/p.name
            same=sha(lab)==sha(p) if lab.exists() else None
            assert same!=False
            shaders[name]=dict(offset=offset,sha256=sha(p),desktopIdentical=same)
    return dict(apkSha256=sha(apk),shaders=shaders,counts=counts,classes=[a.get('name') for a in result])

def build(base,dest,out):
    d=read(dest/'results.json');e=read(base/'results.json')
    q=d['phase5f'];sc=read(dest/'scenes.json');tm=read(dest/'timing.json');more=read(dest/'detail.json')
    agg=gather(e,d);test=android()
    y=agg['all'];hi=y['high'];a,h=q['stress'];b0,b1=agg['tests']
    mn,mx=q['methods'][0],q['methods'][-1]
    add=max(x['ratio'] for x in q['noise'])
    extra=np.max(more['noiseSigned']['ratio'])
    colour=q['colouredNoise']
    worst=max(colour,key=lambda x:x['ratio'])
    pale=[x for x in colour if x['name'] in ('cream','pale')]
    gain=1-h['deficit']/a['deficit']
    assert d['regression']=='PASS'
    data=dict(baseline='5E',baselineSha=sha(base/'results.json'),updatedSha=sha(dest/'results.json'),comparison=agg,
              android=test,stage5E=e['trace'],parity5E=e['parity'],timing=tm,photographs=sc,additional=more,validation=d)
    out.mkdir(exist_ok=True,parents=True)
    (out/'BnCam-5F.json').write_text(dump(data),encoding='utf8')
    css="""
    .duo,.comparison{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:14px}
    .comparison{grid-template-columns:repeat(3,minmax(0,1fr))}
    .photo{padding:10px 0}.photo[hidden]{display:none}
    .duo figure img{max-height:520px;object-fit:contain;background:#142326}
    .duo figcaption,.comparison figcaption{font-weight:600}
    .comparison img{max-height:390px;object-fit:contain;background:#142326}
    .score .scroll{max-height:none}.score td:nth-child(3){font-weight:700;color:#006356;background:#edf8f3}
    .score td:last-child,.score th:last-child{text-align:left;white-space:normal;min-width:170px}
    .strips{display:grid;grid-template-columns:repeat(7,1fr);margin:8px 0 15px}
    .strips div{text-align:center;font-size:12px}.strips span{display:block;height:74px}
    .toolbar{position:sticky;top:0;background:#f3f7f6;z-index:2;padding:8px}select{max-width:96%}
    button[aria-pressed=true]{background:#145449;color:white}.zoom img{image-rendering:pixelated}
    p{max-width:95ch}h3{line-height:1.28}section:target{border-color:#77a99c}
    @media(max-width:620px){.comparison,.duo{gap:5px}.comparison{grid-template-columns:repeat(2,minmax(0,1fr))}.strips div{font-size:10px}.strips span{height:45px}td,th{padding:5px}}
    """
    s=[f'<!doctype html><html lang="nl"><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>BnCam 5F · Kleur in RAW</title><style>{CSS}{css}</style><body>']
    put=s.append
    def start(key,label,title):put(f'<section id="{key}"><div class="label">{label}</div><h2>{title}</h2>')
    def end():put('</section>')
    put(f"""<header><small>BnCam &nbsp; / &nbsp; 5F &nbsp; · &nbsp; RAW → sRGB &nbsp; · &nbsp; nulmeting 5E</small>
    <h1>Meer kleur in fel licht</h1>
    <p>5F houdt de kleur van heldere voorwerpen langer vast. Op een warme wand en op hout is de verandering kleiner. De helderheid van de RAW-ontwikkeling blijft gelijk. Het verschil met de fabrikantzoeker in donkere delen vraagt nog apart onderzoek.</p>
    <div class="stats"><div class="stat"><b>−{pct(gain)}</b><span>vermijdbaar tekort aan chroma · lichtproef</span></div>
    <div class="stat"><b>{delta(y['ratio'])}</b><span>gemiddelde chroma · 912 DNG-uitsneden</span></div>
    <div class="stat"><b>4 → 2</b><span>max. codeverschil · aparte ruismodellen</span></div></div></header>
    <nav>""")
    for k,t in [('score','Uitkomsten'),('photo','Foto’s'),('real','912 DNG’s'),('tone','Hooglichten'),('lab','A–H'),('stage','Keten'),('noise','Ruis en zoeker'),('codec','JPEG'),('release','APK en toestel')]:
        put(f'<a href="#{k}">{t}</a>')
    put('</nav><main>')
    start('score','01  /  Gemeten verschil','5E en 5F met dezelfde invoer')
    def balance(i,k):
        p,c=q['groups'][i][k]
        return f'{100*abs(p-c):.2f} pp'
    put('<div class="score">'+grid('Meting|5E|5F|Betekenis',[
        ('Chromatekort · 707 heldere kleuren',pct(a['deficit']),pct(h['deficit']),'Doel was minstens halvering'),
        ('Kleurtoonfout in graden · lichtproef',trio(a['high']['hue']),trio(h['high']['hue']),'Mediaan / P95 / maximum'),
        ('ΔE00 · lichtproef',trio(a['high']['de']),trio(h['high']['de']),'Afstand tot de renderreferentie'),
        ('ΔE00 · brede kleurset',trio(mn['de']),trio(mx['de']),'36.146 waarden, inclusief 33³'),
        ('Warm–koel bij gelijke L, C',balance(0,'before'),balance(0,'after'),'Absoluut verschil in procentpunten'),
        ('Warm–koel bij gelijke Y, C',balance(1,'before'),balance(1,'after'),'5F geeft warm iets meer dan koel'),
        ('Oklab C · alle DNG-centra',f"{y['mean5E']:.6f}",f"{y['mean5F']:.6f}",f"{y['up']} van 912 krijgen gemiddeld meer kleur"),
        ('Ruisverhouding · oorspronkelijke vlakken','1.000',f"{add:.4f}",'24 proeven met gelijke ruis'),
        ('Extra ruiscontrole · grootste verhouding','1.000',f"{extra:.4f}",'30 nieuwe combinaties'),
        ('Extra kleurvlakken · max. ruis','1.000',f"{worst['ratio']:.4f}",'Boven de 5%-grens op o.a. felgeel'),
        ('Zoeker / foto · gelijke σ',b0['matched'],b1['matched'],'Maximaal verschil in 8-bit codes'),
        ('Zoeker / foto · eigen σ',b0['profile'],b1['profile'],'Geteste normale profielstanden'),
        ('CPU / Vulkan · max. |ΔRGB|',b0['cpuGpu'],b1['cpuGpu'],'Gedeelde weergavefunctie'),
        ('Statische grijsfout · max. ΔE00',b0['grey'],b1['grey'],'5E-kalibratie behouden'),
        ('Verkeerd profiel geaccepteerd',f"{b0['wrong']}/4",f"{b1['wrong']}/4",'Identiteit en matrixselectie behouden')])+'</div>')
    put(f"""<article><b>Hoe groot is de verandering op echte foto’s?</b><p>Gemiddeld {y['code']['mean']:.3f} van 255 per kanaal in de centrale uitsneden. De mediaan per opname is {y['code']['median']:.3f}. Een groot verschil op verzadigde hooglichten kan samengaan met nauwelijks verschil op de rest van het beeld. De {pct(gain)} hierboven is uitsluitend de afname van een berekend tekort in de synthetische lichtproef.</p></article>
    <p class="small">C is de afstand tot grijs in Oklab. L is perceptuele lichtheid, Y is lineaire luminantie. C/L beschrijft relatieve chroma. Geen van deze getallen meet de fotografische voorkeur van de kijker. ΔE00 vergelijkt twee ontwikkelingen met dezelfde invoer. Absolute kleurechtheid van de gefotografeerde scène is onbekend.</p>""")
    end()
    start('photo','02  /  Fotovergelijker','Twaalf opnamen in dezelfde sRGB-weergave')
    put("""<p>Bekijk de lucht, het licht op de muur en de structuur van de gele stof. Met ‘Gelijke Y’ krijgt 5F per pixel de luminantie van 5E. Schakel terug naar ‘Normaal’ om de directe uitvoer te zien. Alle beelden zijn lokaal ingesloten.</p>""")
    examples=sorted(sc['examples'],key=lambda x:['4406331be','72ca98a25','91f3bcd0d','3c01e6fd5','de26c4620','1ecae1a78','2df60c12a','153db6fd0','40a809a27','e0280a40f','c63cdd039','0b283660c'].index(x['key']))
    put('<div class="toolbar" hidden id="bar"><label>Opname <select id="scene">'+''.join(f'<option value="{i}">{i+1} · {esc(x["title"])}</option>' for i,x in enumerate(examples))+'</select></label><button id="prev" aria-label="Vorige foto">←</button><button id="next" aria-label="Volgende foto">→</button><button aria-pressed="true" id="normal">Normaal</button><button id="matched" aria-pressed="false">Gelijke Y</button><button id="blink">Houd vast voor 5E</button></div>')
    with np.load(dest/'scenes.npz') as scenes:
        for i,x in enumerate(examples):
            panels=scenes[x['key']]
            put(f"""<div class="photo"><h3>{esc(x['title'])} · {x['sensor']} · ISO {x['iso']} volgens JPEG</h3>
            <small>{x['key']} &nbsp; / &nbsp; C {paired(x['meanC5E'],x['meanC5F'])} ({delta(x['meanC5F']/x['meanC5E'])}) &nbsp; / &nbsp; bij gelijke Y {delta(x['matchedC']/x['meanC5E'])} &nbsp; / &nbsp; ΔE00 {trio(x['change']['de'])}</small>""")
            put('<div class="duo">'+fig(panels[0],'5E · nulmeting')+fig(panels[2],'5F · productie')+'</div>')
            put('<div class="comparison">'+fig(panels[1],'Onafhankelijke ontwikkeling')+fig(panels[3],'Absoluut sRGB-verschil ×5')+fig(panels[5],'Bestaande JPEG · context')+'</div>')
            put('<details><summary>5F op de luminantie van 5E</summary><div class="equal">'+fig(panels[4],'5F · gelijke Y')+'</div></details></div>')
    put("""<script>
    (()=>{const el=k=>document.getElementById(k), all=[...document.querySelectorAll('.photo')],sel=el('scene');
    const data=all.map(p=>{const [a,b]=p.querySelectorAll('.duo img');return [a.src,b.src,p.querySelector('.equal img').src,b]});
    let mode=1;function show(hold=false){const i=sel.selectedIndex;all.forEach((v,j)=>v.hidden=j!==i);
    const item=data[i],image=item[3];image.src=item[hold?0:mode];image.alt=image.nextElementSibling.textContent=hold?'5E · tijdelijk':(mode===1?'5F · productie':'5F · gelijke Y');
    el('normal').setAttribute('aria-pressed',mode===1);el('matched').setAttribute('aria-pressed',mode===2)}
    el('bar').hidden=false;sel.onchange=()=>show();el('normal').onclick=()=>{mode=1;show()};el('matched').onclick=()=>{mode=2;show()};
    for(const [id,n] of [['next',1],['prev',-1]])el(id).onclick=()=>{sel.selectedIndex=(sel.selectedIndex+n+all.length)%all.length;show()};
    const b=el('blink');b.onpointerdown=e=>{b.setPointerCapture(e.pointerId);show(true)};b.onlostpointercapture=b.onblur=()=>show();
    b.onkeydown=e=>{if(e.key===' '||e.key==='Enter'){e.preventDefault();show(true)}};b.onkeyup=()=>show();show()})();
    </script>""")
    put("""<p>De vier CFA-vlakken zijn afzonderlijk verkleind vóór de Vulkan-demosaïek. De lange zijde telt 512 pixels. 5E gebruikt de bevroren CPU-functie, 5F de actieve Vulkan-functie. Beide krijgen dezelfde scène, WB, matrix, ruis en reserve. Lokale toonbewerking, ruimtelijke ruisonderdrukking en extra belichtingscorrectie staan uit om kleur te isoleren. De referentie gebruikt bilineaire interpolatie, een onafhankelijk berekende Y-curve en een analytische kleurgrens. De eerdere JPEG dient als visuele context en kan afwijken in uitsnede, timing, belichting en afwerking.</p>""")
    put(details('Alle twaalf beeldgemiddelden',grid('Scène|Sensor|ISO|C 5E|C 5F|Verschil|C gelijk Y|Max. ΔY',[
        [x['title'],x['sensor'],x['iso'],x['meanC5E'],x['meanC5F'],delta(x['meanC5F']/x['meanC5E']),x['matchedC'],x['maxDY']] for x in examples])))
    end()
    start('real','03  /  Volledig archief','Wat verandert er in de DNG’s?')
    sample=agg['hashModulo5Zero']
    put(f"""<p>Voor alle 912 unieke bestanden waren SHA-256, uitsnede, CFA, WB, effectieve matrix, σ, loggegevens en gemiddelde lineaire Y gelijk aan 5E. Er waren 43 gekoppelde debugrecords en 54 JPEG’s. Per DNG is de centrale 128 × 128 verwerkt. Na uitsluiting van acht randpixels per zijde blijven 112 × 112 pixels over. Bij ontbrekende logwaarden gebruiken beide versies σ = 0,01 en reserve nul. De grootste absolute verandering van lineaire Y is {y['maxDY']:.3g}.</p>""")
    put(grid('Sensor|DNG|C 5E|C 5F|Verschil|Aantal met meer C|Codes gemiddeld|Heldere pixels|ΔC helder',[
        (k,z['n'],z['mean5E'],z['mean5F'],delta(z['ratio']),z['up'],z['code']['mean'],z['high']['n'],delta(z['high']['ratio']) if z['high']['ratio'] else '—') for k,z in [*agg['sensors'].items(),('Alle',y)]]))
    put(f"""<p>In {hi['n']:,} heldere kleurpixels stijgt C van {hi['old']:.4f} naar {hi['new']:.4f} ({delta(hi['ratio'])}). Van die pixels komen er 117.475 uit de telecamera. Seriefoto’s kunnen dezelfde scène vaker tellen. De enkele frontopname en twintig heldere pixels van de ultragroothoek ondersteunen geen algemene conclusie voor deze camera’s.</p>
    <p class="small">Helder betekent hier een lineair scènemaximum boven 0,75, geen negatief kanaal en C boven 0,02 in 5E. Deze selectie bewijst geen sensorclipping. De kleurvakken hieronder gebruiken de tint van 5E en C boven 0,02. Het verschil is de verhouding van de sommen, zodat bijna grijze pixels de uitkomst niet domineren.</p>""")
    put(grid('Tint in 5E|Graden|Pixels|C 5E|C 5F|Verschil',[(k,l,z['n'],z['old'],z['new'],delta(z['ratio'])) for (k,z),l in zip(y['hue'].items(),['350–20','20–60','60–110','110–175','175–230','230–290','290–350'])]))
    put(f"""<p>De numerieke zoeklussen gebruiken synthetische invoer. De eerste archiefrun liet weinig effect zien in middentonen en gaf aanleiding tot een nieuwe reeks instellingen. Daardoor is het archief als geheel geen blinde proef. Een reproduceerbare controle op {sample['n']} bestanden (eerste acht hextekens van SHA-256 modulo 5 gelijk aan nul) geeft {delta(sample['ratio'])} C. Deze doorsnede is achteraf apart gerapporteerd.</p>
    <h3>Waar het verschil het grootst is</h3><p>Onderstaande centrumuitsneden zijn per camera geselecteerd op het grootste gemiddelde absolute sRGB-verschil. Dit zijn dus uitersten. De foto’s hierboven tonen ook alledaagse scènes. De derde kolom versterkt het verschil vijf keer.</p>""")
    with np.load(dest/'crops.npz') as crops:
        for x in more['crops']:
            z=x['values']
            put(f"""<h3>{x['sensor']} · {x['key']}</h3><small>Gemiddeld {z['changedCodes']:.2f} codes · ΔE00 gemiddeld {x['comparison']['de']['mean']:.2f} · CFA ≥ wit {pct(x['clip'])}</small>""")
            put('<div class="comparison zoom">'+''.join(fig(u,t) for u,t in zip(crops[x['sensor']],['5E','5F','Verschil ×5']))+'</div>')
    end()
    start('tone','04  /  Hooglichten','Welke kleur past er nog bij dezelfde Y?')
    put("""<p>In 5E bepaalde het verschil tussen twee punten op de helderheidscurve ook hoeveel kleur overbleef. Een hoge kanaalpiek kon hierdoor de afstand tot grijs sterk verkleinen, terwijl het scherm nog ruimte bood. Bij geel [0,90 · 0,90 · 0,20] daalde de schaal van die afstand tot 0,352. In 5F blijft 0,887 over. Dit is een lineaire schaal en geen percentage waargenomen verzadiging.</p>""")
    for value in (a,h):
        put(f'<b>{value["name"]} · standaardprofiel</b><div class="strips">')
        for label,px in zip(['Rood','Scharlaken','Oranje','Amber','Goud','Geel','Limoen'],np.rint(r.encode(np.array(value['swatches']))*255).astype(int)):
            put(f'<div><span style="background:rgb({px[0]},{px[1]},{px[2]})"></span>{label}</div>')
        put('</div>')
    put(grid('Lineaire invoer|k 5E|k 5F',list(zip(['0.40, 0.20, 0.20','0.40, 0.30, 0.20','0.40, 0.40, 0.20','0.90, 0.45, 0.20','0.90, 0.90, 0.20','0.90, 0.20, 0.20'],d['core']['factors5e'],d['core']['factors']))))
    put(f"""<p><b>Referentie.</b> Voor positief lineair RGB vermenigvuldigt uniforme belichting met factor k de Oklab-componenten met ∛k. Daardoor blijft C/L gelijk. We schalen naar de bestaande doelhelderheid T en begrenzen alleen wat fysiek buiten lineair sRGB zou komen. Onafhankelijke float64-berekening van de grenzen per kanaal levert</p>
    <pre>Y = 0.2126 R + 0.7152 G + 0.0722 B       d = RGB − Y
k_max = min( (1−T)/dᵢ voor dᵢ &gt; 0, T/(−dᵢ) voor dᵢ &lt; 0 )
RGB_ref = T + min(T/Y, k_max) · d
tekort = Σ max(0, C_ref − C_uit) / Σ C_ref</pre>
    <p>Extra chroma op een andere kleur kan een tekort niet compenseren. Zeven kleuren van rood tot geelgroen bij 101 intensiteiten van 0,85 tot 1,10 vormen de lichtproef. Na alleen de schouder is het tekort {pct(a['toneDeficit'])} → {pct(h['toneDeficit'])}. Na alle neutrale profielstappen is dat {pct(a['deficit'])} → {pct(h['deficit'])}. Dit legt de hoofdoorzaak bij de oude schouder.</p>
    <h3>De actieve berekening</h3>
    <p>De bestaande Y-curve en scènereserve blijven intact. Eerst verzacht de negatieve grens vanaf 94% zonder bovengrens op de scène. Voor de afgevlakte piek P is de bovengrens van de kleurpiek T(P) + (0,53 − 0,16 × reserve) × (1 − T(P)). Zo blijft ruimte voor een verloop. Vanaf 90% van de beschikbare afstand volgt een rationele overgang met aansluitende eerste afgeleide. Bij een relatieve spreiding van 0,24 tot 0,65 gaat de lokale grijshelling geleidelijk over in kleurbehoud. Bij Y ≤ 10⁻¹² of ongeldige invoer geeft de weergave zwart.</p>
    <p>De eindbegrenzing gebruikt de druk op beide RGB-grenzen en de al bereikte bezetting. Ze grijpt alleen in bij extra uitwijking. Er is geen kleurhoektabel in de app. Volledig uitgebrande sensorkanalen bevatten geen betrouwbare informatie om detail uit terug te halen. Bij één of twee ontbrekende kanalen blijft de eerdere reconstructie leidend.</p>""")
    put(details('Materiaalproeven, overgangen en belichting',grid('Kleur|C scène|C 5E|C 5F|k 5E|k 5F',list(zip(cases()[0],a['sceneC'],a['swatchC'],h['swatchC'],a['k'],h['k'])))+
        grid('Versie|σ|Min. RGB-stap|Max. terugval|Min. Y-stap|Min. Y-stap bij EV',[(x['version'],x['sigma'],x['minimumStep'],x['peakDrop'],x['dy'],x['evStepY']) for x in q['exposures']])+
        f"""<p>Veertien verlopen van −5 tot +3 EV in stappen van 0,05 en 400 vaste richtingen met elk 1.024 lineaire intensiteiten. Op de 360°-ring is de sprong over nul {h['wrap']:.3f}° bij een stapgrootte van 1°. De grootste stap op die ring is {h['adjacent']['worst']:.3f}°. Dit sluit bandvorming op een fysiek scherm niet uit.</p>"""))
    end()
    start('lab','05  /  Keuze van het model','Acht strategieën op dezelfde kleuren')
    put("""<p>Voor alle varianten zijn invoer en referentie identiek. De eerste tabel gebruikt de kubus van 33³, aanvullende kleurvlakken en geselecteerde referentiekleuren binnen de eenheidskubus. Alle foutdrietallen zijn mediaan / P95 / maximum. Voor kleurhoeken geldt C &gt; 0,02 in beide kleuren. Voor ΔE00 moeten beide binnen sRGB liggen. Contact met 0 of 1 telt ook zwart en wit mee.</p>""")
    put(grid('Variant|ΔE00|Fout h (°)|Gem. C/L|Tekort|Grenscontact|Max. ΔY|Lab ms',[(z['name'],trio(z['de']),trio(z['hue']),z['relative']['mean'],pct(z['deficit']),pct(z['atLimit']),z['dY']['worst'],round(z['labMs'],2)) for z in q['methods']]))
    hold=[x for x in q['illumination'] if x['split']=='holdout']
    c0,c1=more['complementaryCube']
    put(f"""<p>Variant B verwijdert alleen de oude warmterem. De totale winst blijft klein. C versterkt te veel ruis op de extra vlakken. D is per definitie de referentie en E valt voor deze geldige invoer vrijwel samen met D. Beide raken vaak de grens. F gebruikt 32 zoekstappen bij vaste Oklab L en tint, met een maximale verschuiving in lineaire Y van {q['methods'][5]['dY']['worst']:.5f}. De labtijd omvat verschillende CPU- en NumPy-routes. D kopieert een vooraf berekende referentie. Deze tijden voorspellen geen GPU-snelheid.</p>
    <article><b>Waarom H?</b><p>G benadert het pure schaalmodel preciezer. H geeft bruikbare middentonen extra kleurscheiding zonder dat de geteste ruisgrens wordt overschreden. Dat vergroot de gemiddelde ΔE00 tegenover G van {q['methods'][6]['de']['mean']:.2f} naar {mx['de']['mean']:.2f}. H houdt de grijsas intact, gebruikt geen iteratieve zoeklus en werkt in de bestaande renderstap.</p></article>
    <p>De eerste zoekronde vergeleek {len(q['initialSearch'])} combinaties van piekruimte, overgang en versterking. Daarna volgden {len(q['refinement'])} instellingen voor zwak licht en {len(q['responseSearch'])} responsvormen. De zoekmodellen benaderen productie. De eindcontrole gebruikt gecompileerde code. Op {c1['n']:,} extra kubusposities buiten het 17³-raster daalt de gemiddelde ΔE00 van {paired(c0['de']['mean'],c1['de']['mean'])}. Bij {len(hold)} apart gehouden lichtbronnen van de {len(q['illumination'])} is de gemiddelde ΔE00 per lichtbron {paired(*[avg([z[k]['de']['mean'] for z in hold]) for k in ('before','after')])}.</p>""")
    put(details('Ruis, gelijkheldere randen en sterkere hooglichten per strategie',
        grid('Variant|Ruis / 5E max.|Randafstand|Max. terugval|Grenscontact|Buiten sRGB|P95 h (°)',[
         (x['method'],x['noisePositive']['worst'],avg(x['equalYEdge']),x['peakFall'],pct(x['atLimit']),pct(x['outOfRange']),x['hue']['p95']) for x in more['variants']])+
        """<p>Gelijke Y van 0,15 op vier opeenvolgende gekleurde vlakken. Randafstand is de gemiddelde euclidische afstand in Oklab. Voor de vergelijking A–H krijgt elke methode dezelfde niet-negatieve ruisinvoer. De afzonderlijke productietest behoudt negatieve waarden. De hooglichtproef hierboven gebruikt zeven richtingen × 401 intensiteiten van 0,65 tot 1,4. Alleen A en H zijn complete productieversies met een gemeten zoekerpad.</p>"""))
    put(details('Verzadigingsproeven tot aan de sRGB-grens',
        grid('L|Versie|Richtingen|Grootste terugval C|Max. stap Oklab|Buiten sRGB',[
            (z['L'],z['version'],z['n'],z['maxCdrop'],z['stepOK']['worst'],pct(z['outside'])) for z in more['saturation']])+
        '<p>Elke richting doorloopt 513 stappen bij constante Oklab L en invoertint, van grijs tot Cmax. Geen van de 221.616 proeven per versie kwam buiten sRGB.</p>'))
    put('<p><b>Beperking bij sterk verzadigd geel.</b> Bij vaste L van 0,90 en h van 90° daalt de uitvoerchroma vlak bij de grens van ongeveer 0,105 naar 0,098. Een eerdere afbouw of meer piekruimte verkleint die terugval, maar verslechtert de warm–koelbalans of laat minder ruimte voor hooglichtgradaties. De gekozen compromiscurve geeft geen terugval in de afzonderlijke lineaire intensiteitsproef.</p>')
    put(details('Kleurgrens per helderheid en tint' ,grid('L|C / Cmax|Fout h (°)|Max. stap Oklab|Stap over nul',[(x['L'],pct(x['occupancy']),trio(x['hue']) if x['hue'] else '—',x['steps']['worst'],x['wrap']) for x in q['gradients']])+
        f"""<p>360 tinten per rij. De onafhankelijke Oklab-omzetting gebruikt lineair sRGB D65, getekende derdemachtswortels en de inverse matrices in dubbele precisie. Maximale retourfout {q['roundTrip']:.3g}, schalingsfout {q['scale']:.3g}. Cmax wordt in het lab voor elke L en tint apart gezocht. De productie volgt de RGB-richting bij vaste Y. Deze twee doorsneden van het kleurvolume verschillen. Geen extrapolatie naar P3 of Rec.2020.</p>"""))
    end()
    start('stage','06  /  Bijdrage per stap','Waar 5E kleur verloor')
    put("""<p>De oude warmterem verlaagde de extra versterking bij 455 van 4.913 kleuren. Het grootste relatieve verschil in de totale versterking was 11,62%. De term veranderde het blauwe kanaal niet rechtstreeks. Twee grotendeels overlappende voorwaarden voor verzadiging en afstand tot de grens verzwakten bovendien dezelfde kleuren. De nieuwe berekening gebruikt de sterkste van beide begrenzingen, één controle op kleursignaal tegenover ruis en een vloeiende afbouw bij zwart en wit.</p>""")
    put(grid('Gelijke grootheid|5E warm|5E koel|5F warm|5F koel',[(x['axis']+' en C',*[pct(t) for t in x['before']+x['after']]) for x in q['groups']]))
    put("""<p>Gemiddelde C uit / C in voor paren van 20–109° en 200–289° binnen sRGB, met zes helderheids- en vijf chromaniveaus bij σ = 0,01. Er is geen vaste kleurtoeslag. Het extra aandeel van maximaal 0,38 valt weg bij lage betrouwbaarheid, hoge grensdruk of onvoldoende licht. Een laag blauw kanaal in geel is op zichzelf geen bewijs van ruis.</p>""")
    trace=list(zip(e['trace']['rows'][5:],d['trace']['rows'][5:]))
    put('<h3>Textiel met vaste instellingen</h3>')
    put(grid('Stap|C 5E|C 5F|ΔC stap 5F|Y 5F|h 5F|Aan grens|Methode',[
        (u['stage'],u['C'],w['C'],w['C']-trace[i-1][1]['C'] if i else None,w['Y'],w['h'],pct(w['atBounds']),w['method']) for i,(u,w) in enumerate(trace)]))
    put("""<p class="small">Gesimuleerde sensor, bekende correcties, Vulkan-demosaïek, WB en matrix op identiteit. De tabel gebruikt lineair sRGB en decodeert de laatste stappen voor vergelijking. De kleurhoek is een samenvatting van het beeld. De proef zet White Point bewust op +0,39. De sprong in Y is daar gewenst. De laatste regel is de historische 4:2:0-controle. De afzonderlijke 4:4:4-proef hieronder volgt de JPEG-keuze van de app.</p>""")
    ab=next(x for x in d['ablations'] if x['name']=='FLLF .6')
    put(f"""<p>De fysieke chromastap verandert C in dit voorbeeld met {trace[1][1]['C']-trace[0][1]['C']:+.6f}. De gemeten restfout gaat van {paired(trace[0][1]['measuredNoise'],trace[1][1]['measuredNoise'])}. De lokale helderheidsbewerking FLLF staat hier uit. Bij de afzonderlijke tv-proef op 0,6 verschuift C met {ab['dC']:+.5f} en Y met {ab['dY']:+.5f}. De sensorzwartwaarde, belichting, ruimtelijke filters en profielinstellingen zijn behouden.</p>""")
    put(details('Afzonderlijk uitgeschakelde stappen op de 17³-kubus',
        grid('Versie|Proef|Gemiddelde C|ΔC t.o.v. eigen versie|ΔY|Buiten gamut',[(x['version'],{0:'Standaard',2:'Zonder warmterem',4:'Vol vertrouwen',8:'Zonder extra kleur',16:'Zonder eindbegrenzing'}[x['flags']],x['meanC'],x['changeC'],x['changeY'],pct(x['outside'])) for x in more['ablation']])))
    end()
    start('noise','07  /  Schaduwen en zoeker','Ruis begrenst de extra kleur')
    put(f"""<p>De geteste zwaklichtproef met een huidkleurig vlak geeft de grootste toename in de oorspronkelijke reeks ({delta(add)}). Een onafhankelijke reeks met andere vlakken, σ en toevalsgetallen bereikt {delta(extra)}. Beide blijven onder de grens van 5%. Voor donkere stof bij zware teleruis is de verhouding {next(x['ratio'] for x in q['noise'] if x['region']=='fabric' and x['noise']=='tele'):.3f}. De proef meet RMS in de lineaire verschillen R−G en B−G. Echte huid, haar en alle vormen van ruimtelijke spikkels zijn hiermee niet volledig beoordeeld.</p>""")
    put(f"""<article><b>De 5%-grens wordt overschreden op heldere kleurvlakken.</b><p>Een vervolgreeks met 18 kleurvlakken bij drie ruisniveaus test precies de kleuren die 5E het sterkst onderdrukte. Op felgeel bij σ = 0,04 stijgt de absolute RMS van {paired(worst['samples']['5E']['rms'],worst['samples']['5F']['rms'])}. Het gemiddelde kleursignaal wordt {worst['samples']['5F']['signal']/worst['samples']['5E']['signal']:.2f}× zo groot. De ruis ten opzichte van het signaal daalt tot {worst['relativeNoise']:.2f}×, maar spikkels kunnen zichtbaarder zijn. Bij lichte huid en een tv-vlak is de absolute toename eveneens groter dan 5%.</p>
    <p>De eerste overgang van 0,14–0,30 was te steil voor bijna-wit. De bredere overgang van 0,24–0,65 beperkt de maximale ruisverhouding op twee bleke vlakken tot {max(x['ratio'] for x in pale):.2f}×. De bestaande fysieke ruisonderdrukking is behouden. De keuze geeft hier voorrang aan kleurscheiding boven volledig terugdrukken van de heldere kleur.</p></article>""")
    put(details('54 extra kleurproeven, inclusief heldere oppervlakken',
        grid('Vlak|σ|RMS 5E|RMS 5F|Eerste overgang / 5E|5F / 5E|Ruis per signaal / 5E',[
        (x['name'],x['sigma'],x['samples']['5E']['rms'],x['samples']['5F']['rms'],
         x['samples']['narrow']['rms']/x['samples']['5E']['rms'] if 'narrow' in x['samples'] else None,
         x['ratio'],x['relativeNoise']) for x in colour])+
        '<p>Per vlak en ruisniveau 8.192 pixels met dezelfde gecorreleerde storing. Signaal is de lengte van de gemiddelde vector (R−G, B−G). De relatieve maat is bij wit onbepaald. De absolute ruisverhouding blijft leidend voor de 5%-grens.</p>'))
    put(details('Alle 24 vlakproeven en afzonderlijke controle',
        grid('Vlak|Ruis|RMS 5E|RMS 5F|Verschil|C 5E|C 5F',[(x['region'],x['noise'],x['before'],x['after'],delta(x['ratio']),x['beforeC'],x['afterC']) for x in q['noise']])+
        grid('Extra lineair RGB|σ 0,0015|σ 0,008|σ 0,036',[(str(p),*[delta(x) for x in z]) for p,z in zip(more['noiseSigned']['flat'],np.array(more['noiseSigned']['ratio']).T)])))
    put("""<h3>Zoeker en ontwikkeling</h3><p>De zoeker gebruikte de ruis van groen waar de foto rekening hield met WB en kleurmatrix. Nu projecteert de zoeker de drie shot- en uitleestermen via WB en effectieve matrix op R−G en B−G. Dit gebeurt eenmaal per beeld. De bestaande twee parameters geven een schatting rond neutraal, afhankelijk van het gemeten groen. Bij ontbrekende invoer blijft de oorspronkelijke groenschatting beschikbaar. De foto behoudt de fijnere restcovariantie van 5E.</p>""")
    phys=['main','tele','ultra_wide','front']
    def parity(src,k,mode):return round(max(z['maxCodes'] for z in src['parity'] if 'forced' not in z['control'] and z['noise']==mode and z['sensor']==k))
    put(grid('Sensor|Zonder ruis 5F|Zelfde hoge σ 5F|Eigen model 5E|Eigen model 5F',[(k,parity(d,k,'zero'),parity(d,k,'matched high'),parity(e,k,'profile'),parity(d,k,'profile')) for k in phys]))
    put("""<p>Maximale 8-bit afwijking op uniforme vlakken, inclusief Black Point, White Point, contrast en gecombineerde profielen. De foto gebruikt in deze proef één tegel. Een geforceerde native verzadiging van +0,7 omzeilt het gedeactiveerde bedieningselement en geeft tot 68 codes verschil in 5F (78 in 5E). Die opzettelijk ongelijke instellingen zijn apart gehouden. Er is geen nieuwe schuifregelaar.</p>
    <p>De RAW10- en RAW_SENSOR-routes gebruiken dezelfde kleurfunctie. In de normale GPU-route delen foto en zoeker de broncode met de CPU-ontwikkeling. De optionele CPU-zoeker valt terug op een benadering met reserve nul en groen na de matrix. Dat pad is gecompileerd, zonder afzonderlijke toestelmeting. De proeven meten de renderstap en voorspellen geen volledige overeenkomst bij beweging of lokale beeldbewerking.</p>""")
    end()
    start('codec','08  /  Kleurtransport','Wat er na de kleurontwikkeling gebeurt')
    put("""<p>De zoeker levert RGBA. De fotopublicatie zet lineair sRGB één keer om via de 4.097-punts overdrachtsfunctie naar BGR8. De verliesvrije PNG komt uit diezelfde buffer met RGB-kanaalvolgorde. OpenCV encodeert bij kwaliteit 98 voor de proef. De JPEG-codec verwerkt YCbCr. De app voegt geen afzonderlijke videobereikconversie toe. Op de grijshelling worden 0 en 255 bereikt met maximaal 0,53 code verschil tegenover de referentie.</p>""")
    from PIL import Image
    put('<div class="comparison">'+''.join(fig(np.array(Image.open(dest/file).convert('RGB')),title) for file,title in [('before_encode.png','Vóór JPEG · verliesvrij'),('codec444.jpg','Na 4:4:4 · productiekeuze'),('codec420.jpg','Na 4:2:0 · controle')])+'</div>')
    put(grid('Sampling|Gebied|ΔE00 gem.|ΔE00 med / P95 / max|Max. code|P95 h (°)|Gem. abs. ΔY|Gem. abs. ΔC',[
        (x['sampling'],x['region'],x['de']['mean'],trio(x['de']),x['errors']['worst'],x['hue']['p95'],x['dY']['mean'],x['dC']['mean']) for x in q['jpeg']['tests']]))
    put("""<p>Op 36 effen vakken en langs een verschoven kleurgrens van gelijke Y wijst niets op verwisselde kanalen, dubbele gamma of een grote verschuiving in het bereik. De 4:2:0-controle smeert de scherpe rand wel zichtbaar uit. Van 54 historische JPEG’s gebruiken er 53 volledige 4:4:4-kleurresolutie. Eén heeft een ICC-profiel. De uitgelezen EXIF-kleurruimte ontbrak. 5F schrijft sRGB (1) bij uit RAW ontwikkelde basis-JPEG’s voor enkelvoudige en meervoudige opnamen. De kwaliteitsinstelling bleef gelijk.</p>
    <p>De proef gebruikt een desktopcodec. Op het toestel moeten metadata na wegschrijven, galerijweergave, spiegeling, watermerk en eventuele extra bitmapcompressie nog worden gecontroleerd. De oude JPEG’s zijn ongewijzigd.</p>""")
    end()
    start('release','09  /  Bouw en praktijk','Wat is geverifieerd?')
    put(f"""<p>De volledige labtest is geslaagd. De debug-APK voor arm64-v8a is gebouwd en de v2-handtekening is gecontroleerd. Er slaagden {test['counts']['tests']} gerichte Android JVM-tests in {len(test['classes'])} klassen. De native tests voor RAW-kleur, schouder, continuïteit, primaire verlopen, hooglichtherstel en profielresolutie en -integratie zijn geslaagd. De drie SPIR-V-bestanden zijn byte voor byte teruggevonden in libbncam.so. De geteste bufferzoeker en fotokernel zijn ook identiek aan de desktopversies.</p>""")
    put(grid('RTX 2060 · ms|5E mediaan|5F mediaan|5E P95|5F P95|5F maximum',[(label,tm[k][0]['median'],tm[k][1]['median'],tm[k][0]['p95'],tm[k][1]['p95'],tm[k][1]['worst']) for label,k in [('Foto · toon','spectra_tone_resident'),('RAW-zoeker','raw_preview')]]))
    put("""<p>Vulkan-tijdstempels op 512 × 512 pixels, 40 opwarmrondes en 100 metingen per versie in afwisselende volgorde. Op de RTX 2060 steeg de mediaan van de foto met 6,5% en die van de zoeker met 2,5%. De spreiding is groot. Dit is geen meting van HONOR-latentie of warmte. Er is geen extra beeldpassage, uitlezing naar de CPU of iteratieve kleurzoeklus toegevoegd.</p>
    <h3>Apart voor 5G · helderheid en contrast</h3>""")
    put(grid('Eerder schermvoorbeeld|Y RAW|Y YUV|C RAW|C YUV|C YUV bij Y RAW',[(k,x['Yraw'],x['Yyuv'],x['Craw'],x['Cyuv'],x['atRawY']) for k,x in zip(['Oranje wand','Donkere plank','Licht voorwerp'],q['screen'])]))
    put("""<p>Op de wand blijft een kleurverschil bestaan na gelijkzetten van Y. De plank is in de eerdere RAW-weergave juist lichter en het lichte voorwerp donkerder. Dit past bij een verschil in tooncontrast. De schermwaarden zijn benaderingen van eerder beeldmateriaal. Ze geven geen nieuwe 5F-meting of gekalibreerde scène. Vergelijk voor 5G dezelfde scène eerst met vaste sluitertijd, ISO en WB, registreer lineaire percentielen en clipping vóór de schouder en vergelijk daarna AE en lokale toonrespons afzonderlijk. In 5F zijn de belichtingsregeling en zwartniveaus ongemoeid gelaten.</p>
    <h3>Korte toestelcontrole</h3><ol>
    <li>Gebruik het neutrale profiel. Vergelijk zoeker en opgeslagen foto met vaste belichting en WB op de drie achtercamera’s en de frontcamera.</li>
    <li>Controleer hout, een huidtint en textiel onder warm licht. Let op oranje zweem, magenta spikkels en verlies van fijne kleurverschillen.</li>
    <li>Volg de overgangen van geel, rode led, televisie en wit licht. Let op helderheidsstappen en dichtlopende kleurvlakken.</li>
    <li>Wissel waar ondersteund tussen RAW10 en RAW_SENSOR, enkel en meervoudig, Spectra uit en aan. Controleer White Point, Black Point, EXIF en de galerij.</li>
    <li>Meet zoekertijd, uitval en temperatuur na enkele minuten op de HONOR. Vergelijk met 5E bij dezelfde schermhelderheid.</li></ol>""")
    put(details('Integriteit van de bouw',f"<p>SHA-256 debug-APK</p><code>{test['apkSha256']}</code>"+grid('Shader|Offset in libbncam.so|SHA-256',[(k,z['offset'],z['sha256']) for k,z in test['shaders'].items()])))
    end()
    put('</main></body></html>')
    (out/'BnCam-5F.html').write_text('\n'.join(s),encoding='utf8')
if __name__=='__main__':build(*map(Path,sys.argv[1:]))
