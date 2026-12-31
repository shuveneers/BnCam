"""Build the offline comparison from archived 5D and fresh full 5E results."""
from pathlib import Path
import json,sys
import numpy as np
from report import CSS,fig,palette,table,details,esc
from phase5e import patches,ramp,stats
from run import dump
import reference as r

def generate(before,after):
    a,b=[json.loads((f/'results.json').read_text(encoding='utf8')) for f in (before,after)]
    phase=b['phase5e']
    panels=np.load(after/'panels.npz')
    archive=np.load(before/'panels.npz')
    pa,pb=[z['replay']['rows'] for z in (a,b)]
    old={x['sha256']:x for x in pa}
    assert len(pa)==len(pb)==len(old) and all(x['sha256'] in old for x in pb)
    def parity(z):
        return [round(max(x['maxCodes'] for x in z['parity'] if 'forced' not in x['control'] and (x['noise']=='profile')==mode),4) for mode in (False,True)]
    static=[]
    for p,q in zip(a['matrices']['fallback'],b['matrices']['fallback']):
        assert p['sensor']==q['sensor'] and p['index']==q['index']
        ref,first,last=[np.array(x) for x in (p['reference'],p['post'],q['post'])]
        assert np.allclose(q['reference'],ref,atol=1e-10)
        item=dict(sensor=p['sensor'],endpoint=p['index'],before=p['greyDE00'],after=q['greyDE00'],
                  uvBefore=p['whiteUV'],uvAfter=q['whiteUV'],first=first,last=last,reference=ref)
        for group,x in [('warm',patches[:6]),('cool',patches[6:]),('grey',ramp)]:
            item[group]=[stats(x@ref.T,x@m.T) for m in (first,last)]
        static.append(item)
    w=max(static,key=lambda q:q['before'])
    shots=phase['shots']
    for h in shots:
        h['time']=h['id'].split('_')[-2]
        h['profilePct']=100*h['weight']
        h['deltaPanel']=int(np.max(abs(panels[h['id']].astype(int)-archive[h['id']])))
    cases=[x for h in shots for x in h['tests'] if x['test'] in ('red +0.1%','blue -0.1%','ccm +0.0001','CCT 10','CCT -10')]
    replay=dict(count=len(pb),debug=sum(bool(x['debug']) for x in pb),jpeg=sum(x['pairedJpeg'] for x in pb),
                failed=b['replay']['failed'],maxLinearYDelta=max(abs(x['meanLinearY']-old[x['sha256']]['meanLinearY']) for x in pb),
                changedResolved=sum(x['nativeResolved']!=old[x['sha256']]['nativeResolved'] for x in pb))
    assert not replay['failed']
    data=dict(device=b['device'],git=b['git'],native=b['nativeTest'],shaders=b['shaders'],beforeManifest=a['manifest'],
        afterManifest=b['manifest'],static=static,profilesBefore=a['profiles'],profilesAfter=b['profiles'],
        previewBefore=parity(a),previewAfter=parity(b),replay=replay,phase5e=phase,lights=b['lights'],
        gpu=b['matrices']['gpuMaxError'],coreBefore=a['core'],coreAfter=b['core'],owners=b['matrices']['kotlin']['owner'],
        sourceChecks=b['matrices']['sourceChecks'])
    (after/'comparison.json').write_text(dump(data),encoding='utf8')
    title='BnCam · Kleurmeting 5E'
    css=CSS+"""
    .palette{grid-template-columns:repeat(6,1fr)}.heat{display:grid;grid-template-columns:repeat(3,1fr);gap:3px;margin:9px 0}
    .heat div{font:13px monospace;text-align:center;padding:12px 0}.grid>div{min-width:0}b{font-variant-numeric:tabular-nums}
    @media print{section{break-inside:avoid}.scroll{max-height:none}details{display:none}body{font-size:12px}}
    """
    s=f'<!doctype html><html lang="nl"><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>{title}</title><style>{css}</style><header><small>BNCAM &nbsp; / &nbsp; 5E &nbsp; / &nbsp; {esc(b["device"])}</small><h1>Van sensor naar lineair RGB</h1><p>De statische terugval corrigeert nu het referentieneutraal. Native profielen vereisen een geverifieerde sensor én kalibratie. De vier bestaande opnamen houden hun berekende profielgewichten.</p><div class="stats">'
    for n,t in [(f'{w["before"]:.3f} → {max(x["after"] for x in static):.6f}','grootste ΔE00 · grijs 18%'),('4/4 → 0/4','verkeerde profielen toegelaten'),('1 → 1','max. codeverschil · gelijke ruis'),(str(len(pb)),'dezelfde DNG’s opnieuw verwerkt')]:
        s+=f'<div class="stat"><b>{n}</b><span>{t}</span></div>'
    s+='</div></header><main><section><div class="label">01 &nbsp; / &nbsp; Statische route</div><h2>Het witpunt van de referentiecamera</h2>'
    s+='<p>Vóór 5E ging een al witgebalanceerde vector rechtstreeks door de inverse camerakalibratie. Nu wordt eerst de toegepaste witbalans teruggenomen en daarna de referentiecamera gebalanceerd. Bij diagonale kalibratie vallen die factoren tegen elkaar weg. De tabel vergelijkt alle acht vaste eindpunten met dezelfde onafhankelijke float64-referentie, inclusief dezelfde ForwardMatrix.</p>'
    s+=table(static,'sensor endpoint before after uvBefore uvAfter')
    s+='<small>Before en after zijn ΔE00 bij 18% grijs. De laatste kolommen geven de afstand in CIE 1960 uv tot het verwachte neutraal. Eindpunt 1 is D65 en 2 is A.</small>'
    s+='<h3>Frontcamera · eindpunt 2</h3><div class="grid">'
    for k,label in [('first','5D'),('last','5E'),('reference','Referentie')]:
        rgb=np.vstack([patches,ramp[::4]])@w[k].T
        s+=palette(np.rint(r.encode(rgb)*255).astype('u1'),label+' · warm, koel en grijs')
    s+='</div><div class="grid">'
    bound=np.max(abs(w['first']-w['reference']))
    for k,label in [('first','5D'),('last','5E')]:
        s+='<div><b>'+label+' · matrixfout</b><div class="heat">'
        for v in (w[k]-w['reference']).flat:
            color='194,64,28' if v>=0 else '34,113,163'
            s+=f'<div style="background:rgba({color},{.06+.6*abs(v)/bound})">{v:+.2e}</div>'
        s+='</div></div>'
    s+='</div><small>Gelijke schaal. Oranje is positief, blauw negatief. Alleen de afgebeelde paletten zijn begrensd voor sRGB.</small>'
    groups=[dict(group=label,run=step,**v) for label in ('warm','cool','grey') for step,v in zip(('5D','5E'),w[label])]
    s+=table(groups,'group run inGamutDE00 hueMAE dC dY negative')
    s+='<p>ΔE00 telt alleen stalen binnen beide gamuts. HueMAE is de gemiddelde absolute OKLab-hoekfout in graden waar kleurtoon gedefinieerd is. ΔC en ΔY zijn getekende gemiddelde afwijkingen. Negative telt negatieve kanalen vóór weergave.</p></section>'
    s+='<section><div class="label">02 &nbsp; / &nbsp; Eigenaarschap</div><h2>Waarom de telecamera van profielgewicht wisselt</h2>'
    s+=table(shots,'time sensor camera kelvin w1 fit d width profilePct error')
    s+='<p>De eerste twee opnamen zijn van camera 5. De afstand d is de RMS-afstand tussen de twee op Frobeniusnorm geschaalde post-WB-matrices. De breedte is 0,010 + 0,065 × de begrensde logaritmische WB-fitfout. Het profielgewicht is 1 / (1 + (d / breedte)⁴). Een aparte schaal brengt de gemiddelde neutraalrespons van de framematrix op die van het profiel. W1 is het aandeel van het eerste kalibratielicht. Error vergelijkt het berekende gewicht met de log.</p>'
    z=shots[0]['tests']
    weight=lambda key:next(x['weight'] for x in z if x['test']==key)
    s+=f"""<article><b>Eén variabele per keer</b><p>Met alleen de tweede telematrix daalt het eerste gewicht naar {100*weight('other CCM'):.2f}%. Met alleen de tweede WB blijft het {100*weight('other WB'):.2f}%. De matrixvorm verklaart hier de grote omslag. De historische registerinhoud is onbekend. Deze herhaling gebruikt per foto de eigen DNG-kalibratie.</p></article>
    <p>Bij ±10 K interpolatie, een gainwijziging van 0,1% of één coëfficiënt +0,0001 bedroeg de grootste gewichtsverschuiving {100*max(abs(x['dWeight']) for x in cases):.4f} procentpunt. ISO en belichting zijn geen invoer van deze functie. Zonder geldig paar kan de gekalibreerde route volledig overnemen. Daarom gebruikt de app eerst maximaal 250 ms een compatibel paar. Dit bewijst geen continuïteit bij langdurig metadataverlies.</p>"""
    for h in shots:s+=details(h['time']+' · invloeden',table(h['tests'],'test weight dWeight whiteUV condition inGamutDE00 hueMAE dC dY maxAbs'))
    s+='<h3>Profieltoewijzing bij identieke matrixvorm</h3>'+table(b['profiles']['sensors'],'sensor camera matched collisionRejected wrongOnlyAccepted pcsError')
    s+='<p>Alleen de unieke combinatie van sensorautoriteit en statische vingerafdruk is toelaatbaar. Een ontbrekende, verouderde, dubbele of vreemde sleutel valt af. De matrixafstand blijft een extra controle. De gekoppelde DNG-route behoudt haar eerdere XYZ-D50-nauwkeurigheid. Op deze telefoon zijn vier profielen beschikbaar.</p></section>'
    s+='<section><div class="label">03 &nbsp; / &nbsp; Witbalans en adaptatie</div><h2>Warme belichting en neutraal zijn aparte vragen</h2>'
    s+='<p>Historisch verschoof [1,42321 · 1 · 2,51388] naar [1,23825 · 1 · 2,90057] bij een scènebijdrage van 0,878758. De oorspronkelijke scènegegevens ontbreken. De herhaling gebruikt de oude gains als tegenproef. In alle tien synthetische scènes behouden exact, recent, alleen gains en expliciet de invoer. De vier 5C-logs geven eveneens nul scènebijdrage. Een geschatte correctie voor een scène zonder metadata is geen gemeten lichtbron.</p>'
    s+=details('Tien scènes · met en zonder Camera2',table([dict(scene=x['scene'],exact=x['authority'],unanchored=y['authority'],fallbackRGB=y['final']) for x,y in zip(phase['awb'][::5],phase['awb'][4::5])],'scene exact unanchored fallbackRGB'))
    cats=phase['adaptation']
    s+=f"""<h3>Bradford en CAT16</h3><p>Beide float64-methoden brengen het bronwit naar het doelwit. De grootste fout voor identiteit, witpunt en inverse was {max(max(x['Bradford'],x['CAT16']) for x in cats):.2e}. De native Bradford-matrix wijkt maximaal {max(x['nativeError'] for x in cats):.2e} af. De reciproke temperatuurgewichten verschillen maximaal {phase['reciprocalMax']:.2e} bij 2.500–7.500 K in beide volgordes. CIE 1960 gebruikt 4X en 6Y als tellers. Positieve Duv wijst naar de normaal met positieve v-component.</p>"""
    s+=table([x for x in b['lights'] if x['light'] in ['A','D50','D65','D75','FL2','P3000_+0.005','P3000_-0.005']],'light kelvin duv bradfordCat16DeltaE')
    s+='<p>De tabel vergelijkt de twee modellen op spectrale stalen. Het verschil is geen ranglijst van nauwkeurigheid. Camera2 bereikt lineair sRGB direct. Een ForwardMatrix bereikt D50 en vraagt één omzetting naar D65. Bradford blijft actief.</p></section>'
    noise=[n for shot in shots for n in shot['noise']]
    s+=f"""<section><div class="label">04 &nbsp; / &nbsp; Uitvoering</div><h2>Lineaire kleur, ruis en weergave</h2>
    <p>Asymmetrische basisproef op Vulkan, grootste absolute fout {data['gpu']['correct']:.2e}. Transponeren zou {data['gpu']['transposed']:.3f} geven. De fout bij voortijdig afknippen is {data['gpu']['clamp']:.3f}. De 4.913 kleurstalen en aanvullende grensgevallen geven maximaal {max(x['maxAbs'] for x in b['core']['parity']):.2e} verschil tussen CPU en Vulkan in de gedeelde weergavestap.</p>
    <p>Preview tegenover opname, gelijke ruis {parity(a)[0]:g} → {parity(b)[0]:g} codewaarde. Afzonderlijke ruismodellen {parity(a)[1]:g} → {parity(b)[1]:g}. De kunstmatig geforceerde, uitgeschakelde verzadigingsregelaar is apart gehouden.</p>
    <p>De bestaande ruisdoorgifte gebruikt de effectieve matrix na menging. Voor T = M × diag(g) is de maximale afwijking van TΣTᵀ in {len(noise)} proeven {max(n['maxError'] for n in noise):.2e}. Kleinste eigenwaarde {min(n['minEigen'] for n in noise):.2e}. De gecorreleerde demosaic-invoer, fusiefactor en belichtingsschaal zijn gecontroleerd gesimuleerd. Dit meet geen volledige ruimtelijke ruis of niet-lineaire tabel op een toestel.</p>
    <p>De shaderproef en de Kotlin-basisproef draaiden afzonderlijk. De JNI- en push-constantoverdracht is in broncode gecontroleerd en voor Android gebouwd. Er was geen live Android-sessie.</p></section>"""
    s+=f"""<section><div class="label">05 &nbsp; / &nbsp; Herhaling</div><h2>{len(pb)} DNG’s, {replay['jpeg']} JPEG’s en {replay['debug']} debugrecords</h2>
    <p>Dezelfde bestanden op SHA-256, met vaste opnamegegevens. Het maximale verschil in gemiddelde lineaire Y was {replay['maxLinearYDelta']:.3g}. Aantal gewijzigde profielresoluties {replay['changedResolved']}. De gecontroleerde profielkeuze per DNG is gelijk gehouden. De vier onderstaande bronuitsneden onderbouwen reproduceerbaarheid. Er is geen gekalibreerde scène om absolute kleurfouten te meten.</p>
    <p>Van links naar rechts staan per opname de lineaire referentieverwerking met bilineaire demosaic, LibRaw, alleen het DNG-model, Vulkan, viermaal het absolute verschil met de eerste kolom en de echte JPEG. Alle voorbeelden zijn voor weergave gecodeerd. De JPEG is een losse centrale uitsnede.</p>"""
    for h in shots:s+=fig(panels[h['id']],h['time']+' · '+h['sensor']+f" · maximaal verschil met de 5D-panelen {h['deltaPanel']} codes")
    s+=f"""</section><section><div class="label">06 &nbsp; / &nbsp; Vervolg</div><h2>Afgrenzing en toestelcontrole</h2>
    <p>Voor 5F blijft de weergave van warme kleuren open. Op {b['core']['affected']} van 4.913 stalen verlaagt de bestaande warmtebeperking de extra kleurversterking met maximaal {100*b['core']['maxLoss']:.2f}%. Dit is geen rechtstreeks gemeten chromaverlies van de sensor. De schouder en gamutcompressie zijn afzonderlijk te beoordelen. De belichtingsregeling is ongewijzigd en blijft bij 5G.</p>
    <ol><li>Fotografeer een grijskaart en warme kleurstalen onder constant daglicht en kunstlicht. Houd belichting en instellingen gelijk. Bewaar DNG, JPEG en debuglog.</li><li>Wissel groothoek, hoofd, tele en terug. Probeer digitale zoom en heropen de sessie. Controleer camera-ID, vingerafdruk, tijdstempel en profielreden.</li><li>Vergelijk bij dezelfde metadata de lineaire fingerprint van preview en opname. Controleer WB, uiteindelijke matrix, profielgewicht en één toepassing. Herhaal met handmatige WB en een lensmatrix.</li></ol>
    <p><a href="https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics">CameraCharacteristics</a> · <a href="https://developer.android.com/reference/android/hardware/camera2/CaptureResult">CaptureResult</a> · <a href="https://www.kronometric.org/phot/processing/DNG/dng_spec_1.4.0.0.pdf#page=82">Adobe DNG 1.4, hoofdstuk 6</a></p></section></main></html>"""
    (after/'comparison.html').write_text(s,encoding='utf8')
if __name__=='__main__':generate(*map(Path,sys.argv[1:]))

