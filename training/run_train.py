"""Run openWakeWord's train.py after teaching its pronunciation dictionary a few words it lacks
(e.g. "jarvis"), so it can generate sound-alike negative examples without an extra model download."""
import runpy, sys
import pronouncing

pronouncing.init_cmu()
EXTRA = {
    "jarvis": "JH AA1 R V IH0 S",
    "sup": "S AH1 P",
    "jervis": "JH ER1 V IH0 S",
}
for word, phones in EXTRA.items():
    if not pronouncing.phones_for_word(word):
        pronouncing.pronunciations.append((word, phones))
        pronouncing.lookup.setdefault(word, []).append(phones)
        pronouncing.rhyme_lookup.setdefault(pronouncing.rhyming_part(phones), []).append(word)

sys.argv = ["train.py"] + sys.argv[1:]
runpy.run_path("openwakeword/openwakeword/train.py", run_name="__main__")
