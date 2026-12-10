"""Write the training config for the "Jarvis" wake word."""
import sys, os, yaml
smoke = len(sys.argv) > 1 and sys.argv[1] == "smoke"
cfg = yaml.safe_load(open("openwakeword/examples/custom_model.yml"))
cfg["model_name"] = "jarvis"
# Jarvis should wake on "Jarvis" anywhere in a sentence, so train on the word alone and common lead-ins.
cfg["target_phrase"] = ["jarvis", "hey jarvis", "yo jarvis", "sup jarvis", "okay jarvis", "jarvis,"]
cfg["custom_negative_phrases"] = ["travis", "harvest", "nervous", "service", "marvelous", "jervis",
                                  "carvings", "starving", "jar of this", "chavez", "davis", "artist"]
cfg["n_samples"] = 300 if smoke else 8000
cfg["n_samples_val"] = 100 if smoke else 1500
cfg["steps"] = 300 if smoke else 30000
cfg["tts_batch_size"] = 25
cfg["target_false_positives_per_hour"] = 0.2
cfg["piper_sample_generator_path"] = "./piper-sample-generator"
cfg["output_dir"] = "./jarvis_model"
cfg["rir_paths"] = ["./mit_rirs"]
cfg["background_paths"] = [p for p in ["./audioset_16k", "./fma"] if os.path.isdir(p) and os.listdir(p)]
cfg["background_paths_duplication_rate"] = [1] * len(cfg["background_paths"])
cfg["false_positive_validation_data_path"] = "validation_set_features.npy"
cfg["feature_data_files"] = {"ACAV100M_sample": "openwakeword_features_ACAV100M_2000_hrs_16bit.npy"}
yaml.dump(cfg, open("jarvis.yml", "w"))
print(yaml.dump(cfg))
