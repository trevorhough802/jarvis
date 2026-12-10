"""Score wake word models on held-out data: recall on synthetic "Jarvis" test clips, rejection of
sound-alike phrases, and false wake-ups per hour on ~11 hours of everyday audio.
Usage: python training/evaluate.py model1.onnx [model2.onnx ...]"""
import sys
import numpy as np
import onnxruntime as ort

pos = np.load("jarvis_model/jarvis/positive_features_test.npy").astype(np.float32)
neg = np.load("jarvis_model/jarvis/negative_features_test.npy").astype(np.float32)
stream = np.load("validation_set_features.npy").astype(np.float32)
hours = stream.shape[0] * 0.08 / 3600

def scores(sess, x):
    name = sess.get_inputs()[0].name
    return np.array([sess.run(None, {name: x[i:i + 1]})[0].ravel()[0] for i in range(len(x))])

def stream_scores(sess):
    name = sess.get_inputs()[0].name
    out = np.empty(stream.shape[0] - 16)
    for i in range(len(out)):
        out[i] = sess.run(None, {name: stream[None, i:i + 16]})[0].ravel()[0]
    return out

def wakeups(s, th, consecutive):
    events, i, run = 0, 0, 0
    while i < len(s):
        run = run + 1 if s[i] >= th else 0
        if run >= consecutive:
            events += 1; i += 25; run = 0  # 2 s refractory after a wake
        else:
            i += 1
    return events / hours

lines = [f"Validation audio: {hours:.1f} h; {len(pos)} positive clips; {len(neg)} sound-alike clips", ""]
for path in sys.argv[1:]:
    sess = ort.InferenceSession(path)
    p, n, s = scores(sess, pos), scores(sess, neg), stream_scores(sess)
    lines.append(f"== {path}")
    lines.append("threshold | recall | sound-alike accepted | false wakes/h (1 frame) | false wakes/h (2 frames)")
    for th in [0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9]:
        lines.append(f"{th:.1f} | {np.mean(p >= th):.3f} | {np.mean(n >= th):.3f} | {wakeups(s, th, 1):.2f} | {wakeups(s, th, 2):.2f}")
    lines.append("")
print("\n".join(lines))
open("eval.txt", "w").write("\n".join(lines))
