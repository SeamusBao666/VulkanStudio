"""Offline cross-check of R2 evidence. One CSV row per attempted trial. No ADB."""
import csv
import json
from pathlib import Path
import re

root=Path(__file__).resolve().parents[3]/'results'

def summarize(folder):
    lines=(folder/'metrics.jsonl').read_text(encoding='utf8').splitlines()
    signals=[]
    malformed=0
    for line in lines:
        try:
            row=json.loads(line)
            if isinstance(row,dict) and 'event' in row:signals.append(row)
            else:malformed+=1
        except ValueError:malformed+=1
    stage=(folder/'test.txt').read_text(encoding='utf8')
    report=json.loads((folder/'summary.json').read_text(encoding='utf8'))
    case=report['case']
    start=next((s for s in signals if s['event']=='case_start'),{})
    passed=re.search(r'^INSTRUMENTATION_RESULT: local4b=PASS '+re.escape(case)+r' (\d+)ms\s*$',stage,re.M)
    indices=[i for i,s in enumerate(signals) if s['event']=='trial'] or [0]
    complete=bool(report.get('passed') and passed and start.get('case')==case and not malformed
                  and len(indices)==(2 if case=='long-pair' else 1))
    first=signals[indices[0]] if signals else {}
    for i,lo in enumerate(indices):
        hi=indices[i+1] if i+1<len(indices) else len(signals)
        yield trial(folder.name,report,start,first,signals[lo:hi],complete,passed[1] if passed else None,malformed)

def trial(folder,report,start,first,signals,complete,elapsed,malformed):
    case=report['case']
    events=lambda name:[s for s in signals if s['event']==name]
    one=lambda name:next(iter(events(name)),{})
    trial=one('trial')
    responses=events('response')
    calls=[(t['id'],t['name']) for r in responses for t in r.get('tools',[])]
    names=[n for _,n in calls]
    phase=lambda name:[s for s in events('tool') if s['phase']==name]
    pairs=lambda name:[(s['id'],s['name']) for s in phase(name)]
    matched=(calls==pairs('STARTED')==pairs('COMPLETED') and len(calls)==len(set(i for i,_ in calls))
             and not phase('FAILED'))
    receipts=events('receipt')
    clean=names==[s['name'] for s in receipts] and all(not r.get('error') for r in receipts)
    verified=one('verified_run')
    ok=complete
    verified_trial=None
    if case in ('repair','long','long-pair','multi','undo','discover'):
        # Keep the combined outcome failed when the second trial is interrupted.
        # A preceding native run can still be proven from its own instrumented readback.
        verified_trial=bool(not malformed and start.get('case')==case and matched and clean
            and one('finish').get('ok') and one('release') and not any(r.get('reasoningChars') for r in responses)
            and {'read','edit','run'}<=set(names) and names.count('edit')==1
            and (case!='discover' or (one('discover_read').get('matchedIds')==len(calls) and names.count('run')==1))
            and (case!='multi' or one('multi_read').get('header') and one('multi_read').get('entry'))
            and (case not in ('undo','discover') or one('undo').get('restored'))
            and (case=='discover' or ('log' in names and one('diagnostic'))) and verified.get('exitCode')==0 and verified.get('outputMatched'))
        ok=bool(ok and verified_trial)
    timings=[r.get('timings') or {} for r in responses]
    t=timings[0] if timings else {}
    def total(key):
        if timings and all(isinstance(r.get(key),(float,int)) for r in timings):
            return sum(r[key] for r in timings)
    # First token comes from prefill. No interval is attributed to it.
    tokens=total('predicted_n')
    intervals=sum(max(0,r['predicted_n']-1) for r in timings) if tokens else 0
    duration=total('predicted_ms')
    def delta(a,b):
        return a-b if isinstance(a,int) and isinstance(b,int) else None
    times=lambda name:one(name).get('ms')
    def peak(rows,key,fn=max):
        return fn((s[key] for s in rows if isinstance(s.get(key),(float,int)) and s[key]>=0),default=None)
    metric=lambda key,i=1:(report.get(key) or [None,None])[i]
    samples=events('sample')
    starts={s['id']:s['ms'] for s in phase('STARTED') if s['name']=='run'}
    spans=[(starts[s['id']],s['ms']) for s in phase('COMPLETED') if s['id'] in starts]
    during=[s for s in samples if any(lo<=s['ms']<=hi for lo,hi in spans)]
    same=trial.get('index',0)>1
    stop=one('stop')
    sessions={r.get('session') for r in events('request')}
    traffic=next((r for r in events('uid_traffic') if r.get('scope')=='model'),{})
    return dict(folder=folder,case=case,trial=trial.get('index'),passed=ok,
        instrumentation_pass=report.get("passed"),verified_trial=verified_trial,malformed_metrics=malformed,case_elapsed_ms=elapsed,
        pid=start.get('pid'),without_internet=start.get('noNetwork'),window=trial.get('window',start.get('window')),restored=start.get('restoredLocal'),
        tx_model_bytes=traffic.get('txDeltaBytes'),rx_model_bytes=traffic.get('rxDeltaBytes'),
        complete_traffic=traffic.get('complete'),interruption=report.get('interruption'),
        same_process=trial.get('pid')==first.get('pid') if same else None,
        same_source=trial.get('sourceId')==first.get('sourceId') if same else None,
        session=one('request').get('session'),session_count=len(sessions),loads=len(events('load')),
        request_to_finish_ms=delta(times("finish"),times("request")),trial_to_verified_ms=delta(times("verified_run"),times("trial")),
        loaded_ms=one("load").get("loadMs"),ttft_ms=t.get('ttft_ms'),
        request_to_decode_ms=delta(times('decode'),times('request')),first_response_ms=one('response').get('totalMs'),
        first_tokens=t.get('first_rendered_tokens'),tools_delta=t.get('first_tool_delta_tokens'),
        prefill_tps=t.get('prompt_per_second'),decode_tps=round(intervals*1000/duration,2) if duration and intervals else None,
        processed_tokens=total('prompt_n'),cached_tokens=total('cache_n'),first_cache_n=t.get('cache_n'),
        generated_tokens=tokens,last_context=responses[-1].get('usage',{}).get('prompt_tokens') if responses else None,
        tools=' '.join(names),matched_ids=matched if calls else None,receipts_ok=clean if calls else None,
        log_bytes=one('diagnostic').get('bytes'),actual_exit=verified.get('exitCode'),compile_ms=verified.get('compileMs'),
        run_ms=verified.get('runMs'),stop_phase=stop.get('boundary'),stop_ms=delta(stop.get('inactiveMs'),stop.get('pressedMs')),
        stop_to_release_ms=delta(times('release'),stop.get('pressedMs')),errors=' '.join(str(s.get('kind')) for s in events('error')),
        peak_process_pss_kib=peak(signals,'pssKiB'),process_lifetime_rss_hwm_kib=peak(samples,'peakRssKiB'),
        run_pss_sample_kib=peak(during,'pssKiB'),release_pss_kib=one('release').get('pssKiB'),
        max_thermal=peak(samples,'thermal'),max_battery_deciC=peak(samples,'batteryDeciC'),
        max_ui_ping_ms=peak(samples,'uiQueueMs'),ui_timeouts=sum(bool(s.get('uiPingTimeout')) for s in samples),
        trial_min_available_bytes=peak(samples,'available',min),release_after_finish_ms=delta(times('release'),times('finish')),
        # Host samples span the entire instrumentation, not a single trial.
        case_host_thermal=metric('hostThermal'),thermal_stop=report.get('thermalStop'),
        case_host_pss_kib=metric('packagePssKiB'),case_system_min_available_kib=metric('availableKiB',0),
        case_gfx_process_kib=metric('gfxProcessPssKiB'),case_gfx_accounted_kib=metric('gfxAccountedKiB'))

if __name__=='__main__':
    summaries=[s for f in sorted(root.glob('*-*/summary.json')) for s in summarize(f.parent)]
    if not summaries:raise SystemExit('No completed collections')
    with (root/'cases.csv').open('w',encoding='utf-8-sig',newline='') as out:
        w=csv.DictWriter(out,fieldnames=list(summaries[0]))
        w.writeheader()
        w.writerows(summaries)
    for r in summaries:
        print(r['folder'],r['trial'],r['passed'],r['tools'],r['matched_ids'],r['decode_tps'],r['peak_process_pss_kib'])
