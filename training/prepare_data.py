"""Download the audio data used to train the "Jarvis" wake word (run by .github/workflows/train-wakeword.yml).
Follows openWakeWord's official automatic_model_training notebook."""
import os, sys, subprocess
from pathlib import Path
import numpy as np
import scipy.io.wavfile
from tqdm import tqdm
import datasets

FMA_HOURS = float(sys.argv[1]) if len(sys.argv) > 1 else 1.0

def save(path, arr):
    scipy.io.wavfile.write(path, 16000, (np.clip(arr, -1, 1) * 32767).astype(np.int16))

# 1. Room impulse responses (makes synthetic speech sound like real rooms)
os.makedirs("mit_rirs", exist_ok=True)
rirs = datasets.load_dataset("davidscripka/MIT_environmental_impulse_responses", split="train", streaming=True)
for row in tqdm(rirs, desc="rirs"):
    save(os.path.join("mit_rirs", row["audio"]["path"].split("/")[-1]), row["audio"]["array"])

ok_backgrounds = 0
# 2. Background noise: one AudioSet shard
try:
    os.makedirs("audioset", exist_ok=True)
    subprocess.run(["wget", "-q", "-O", "audioset/bal_train09.tar",
                    "https://huggingface.co/datasets/agkphysics/AudioSet/resolve/main/data/bal_train09.tar"], check=True)
    subprocess.run(["tar", "-xf", "bal_train09.tar"], cwd="audioset", check=True)
    os.makedirs("audioset_16k", exist_ok=True)
    files = [str(p) for p in Path("audioset").glob("**/*.flac")]
    ds = datasets.Dataset.from_dict({"audio": files}).cast_column("audio", datasets.Audio(sampling_rate=16000))
    for row in tqdm(ds, desc="audioset"):
        save(os.path.join("audioset_16k", row["audio"]["path"].split("/")[-1].replace(".flac", ".wav")), row["audio"]["array"])
    ok_backgrounds += 1
except Exception as e:
    print("AudioSet download failed:", e)

# 3. Background music: Free Music Archive clips
try:
    os.makedirs("fma", exist_ok=True)
    fma = datasets.load_dataset("rudraml/fma", name="small", split="train", streaming=True)
    fma = iter(fma.cast_column("audio", datasets.Audio(sampling_rate=16000)))
    for _ in tqdm(range(int(FMA_HOURS * 3600 // 30)), desc="fma"):
        row = next(fma)
        save(os.path.join("fma", row["audio"]["path"].split("/")[-1].replace(".mp3", ".wav")), row["audio"]["array"])
    ok_backgrounds += 1
except Exception as e:
    print("FMA download failed:", e)

if ok_backgrounds == 0:
    sys.exit("No background audio could be downloaded")
