"""Align generated narration to existing edits; replace both audio tracks losslessly for video."""
from pathlib import Path
import hashlib
import json
import re
import shutil
import subprocess
import wave
import imageio_ffmpeg
import numpy as np
from scipy.ndimage import maximum_filter1d, gaussian_filter1d

ROOT = Path(__file__).resolve().parents[2]
A = ROOT / 'docs/media/v0.1.0'
B = ROOT / 'build/promo-20261201'
D = B / 'audio-v2'
FF = imageio_ffmpeg.get_ffmpeg_exe()
SR = 48000
N = SR * 30


def decode(path, filters=None):
    cmd = [FF, '-v', 'error', '-i', str(path)]
    if filters:
        cmd += ['-af', filters]
    result = subprocess.run(cmd + ['-f', 'f32le', '-ac', '2', '-ar', str(SR), '-'], capture_output=True, check=True)
    return np.frombuffer(result.stdout, dtype='<f4').reshape(-1, 2).copy()


def write_wav(path, samples):
    with wave.open(str(path), 'wb') as output:
        output.setnchannels(2)
        output.setsampwidth(2)
        output.setframerate(SR)
        output.writeframes((np.clip(samples, -1, 1) * 32767).astype('<i2').tobytes())


def trim_silence(samples):
    step = 480
    bins = len(samples) // step
    rms = np.sqrt(np.mean(samples[:bins * step].reshape(bins, step, 2)**2, axis=(1, 2)))
    active = np.flatnonzero(rms > max(0.0025, rms.max() * 0.025))
    if not len(active):
        raise ValueError('Empty narration')
    start = max(0, int(active[0] * step - SR * 0.045))
    end = min(len(samples), int((active[-1] + 1) * step + SR * 0.09))
    return samples[start:end]


def main():
    plan = json.loads((ROOT / 'tools/promo/audio-v2-plan.json').read_text(encoding='utf-8'))
    delivery = json.loads((B / 'audio-v2-delivery.json').read_text(encoding='utf-8'))
    music = decode(D / 'music-v2.mp3', 'loudnorm=I=-20:TP=-3:LRA=9')
    assert len(music) >= N - SR * .1, 'Music shorter than requested'
    music = np.pad(music[:N], ((0, max(0, N-len(music))), (0, 0)))
    voice = np.zeros((N, 2), np.float32)
    cues = []
    srt = []
    for index, cue in enumerate(plan['voice']['cues'], 1):
        path = D / f'narration-{index:02}.mp3'
        raw = trim_silence(decode(path))
        available = cue['end'] - cue['start']
        speed = max(1., len(raw) / SR / available)
        assert speed < 1.45, (index, speed, 'Rewrite narration rather than rushing')
        if speed > 1:
            temp = D / f'voice-trim-{index:02}.wav'
            write_wav(temp, raw)
            raw = decode(temp, f'atempo={speed:.6f}')
        # Match speech level, keeping breath, consonants and the complete final word.
        rms = np.sqrt(np.mean(raw**2))
        raw *= min(0.125 / max(rms, 1e-8), 0.82 / max(abs(raw).max(), 1e-8))
        raw[:240] *= np.linspace(0, 1, 240)[:, None]
        raw[-480:] *= np.linspace(1, 0, 480)[:, None]
        start = int(cue['start'] * SR)
        end = start + len(raw)
        assert end <= int((cue['end'] + .05) * SR) and end < N
        voice[start:end] += raw
        cues.append({'text': cue['text'], 'start': cue['start'], 'end': end / SR, 'postSpeed': speed})
        def stamp(t):
            ms = round(t * 1000)
            return f'{ms//3600000:02}:{ms//60000%60:02}:{ms//1000%60:02},{ms%1000:03}'
        srt += [str(index), f"{stamp(cue['start'])} --> {stamp(end/SR)}", cue['text'], '']
    # Look-ahead ducking with a smooth release, music rises naturally between phrases.
    step = 480
    energy = np.sqrt(np.mean(voice.reshape(-1, step, 2)**2, axis=(1, 2)))
    activity = maximum_filter1d((energy > .008).astype(float), size=19)
    activity = gaussian_filter1d(activity, sigma=5)
    envelope = np.interp(np.arange(N), np.arange(len(activity))*step, activity)
    duck = 1.0 - .57 * envelope
    timeline = np.arange(N) / SR
    fade = np.minimum(1, timeline/.12) * np.minimum(1, (30-timeline)/.65)
    music *= (duck * fade)[:, None]
    mixed = music + voice
    # Rare coincident peaks receive gentle limiting; retain musical dynamics.
    mixed = np.where(abs(mixed) > .89, np.sign(mixed)*(.89+.08*np.tanh((abs(mixed)-.89)/.08)), mixed)
    master = D / 'master-v2.wav'
    write_wav(master, mixed)
    subprocess.run([FF, '-y', '-v', 'error', '-i', str(master), '-c:a', 'aac', '-b:a', '192k', str(A / 'spektramat-soundtrack-v2.m4a')], check=True)
    write_wav(D / 'narration-v2.wav', voice)
    (A / 'spektramat-narration.zh-CN.srt').write_text('\n'.join(srt), encoding='utf-8')
    (D / 'aligned-cues.json').write_text(json.dumps(cues, ensure_ascii=False, indent=2), encoding='utf-8')
    report = {'method': 'LibTV generated evolving score + eight Mandarin voice cues; smooth voice ducking; video stream copy', 'sampleRate': SR, 'duration': 30, 'peakDbFS': float(20*np.log10(abs(mixed).max())), 'cues': cues, 'sources': [], 'videos': []}
    for f in delivery['files']:
        p = D / f['filename']
        assert p.stat().st_size == f['sizeBytes']
        report['sources'].append({**f, 'sha256': hashlib.sha256(p.read_bytes()).hexdigest()})
    for orientation in ['landscape', 'portrait']:
        name = f'spektramat-v010-{orientation}.mp4'
        original = A / name
        backup = B / f'spektramat-v010-{orientation}-audio-v1.mp4'
        if not backup.exists():
            shutil.copy2(original, backup)
        target = B / f'spektramat-v010-{orientation}-audio-v2.mp4'
        subprocess.run([FF, '-y', '-v', 'error', '-i', str(backup), '-i', str(master), '-map', '0:v:0', '-map', '1:a:0', '-c:v', 'copy', '-c:a', 'aac', '-b:a', '192k', '-t', '30', '-movflags', '+faststart', str(target)], check=True)
        subprocess.run([FF, '-v', 'error', '-i', str(target), '-f', 'null', '-'], check=True)
        def video_hash(p):
            return subprocess.run([FF, '-v', 'error', '-i', str(p), '-map', '0:v:0', '-c', 'copy', '-f', 'hash', '-hash', 'sha256', '-'], capture_output=True, text=True, check=True).stdout.strip()
        assert video_hash(backup) == video_hash(target), 'Video changed unexpectedly'
        shutil.copy2(target, original)
        probe = subprocess.run([FF, '-hide_banner', '-i', str(original), '-af', 'ebur128=peak=true', '-f', 'null', '-'], capture_output=True, text=True, check=True).stderr
        report['videos'].append({'file': name, 'sha256': hashlib.sha256(original.read_bytes()).hexdigest(), 'videoStreamUnchanged': True, 'decode': 'passed', 'loudness': probe[probe.rfind('Summary:'):].strip()})
        print(name, 'replaced and decoded', flush=True)
    (A / 'audio-v2-production.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps({'cues': cues, 'peakDbFS': report['peakDbFS'], 'videos': report['videos']}, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
