"""Génère des voix PROVISOIRES (synthèse vocale espeak-ng, français) dans sounds/voice/.
Usage : pip install espeakng-loader numpy ; python3 generer_voix.py <dossier_sortie>
Remplace-les plus tard par de vraies voix (voir voix/SCRIPT_VOIX.md) avec les mêmes noms de fichier."""
import ctypes, subprocess, sys, os, wave, tempfile
import numpy as np
import espeakng_loader

LINES = {
    "start": "C'est parti ! Bienvenue dans Shine Roulettinette !",
    "countdown": "Nouvelle contrainte dans... trois... deux... un !",
    "select": "La roue tourne... qui sera la prochaine victime ?",
    "level_1": "Facile. Tranquille.",
    "level_2": "Ça se corse...",
    "level_3": "Aïe, ça va piquer !",
    "level_4": "Oh non, pas celle-là !",
    "level_5": "C'est le chaos total !",
    "pause": "Partie en pause.",
    "exhausted": "La roulette est épuisée !",
}

lib = ctypes.CDLL(espeakng_loader.get_library_path())
lib.espeak_Initialize.restype = ctypes.c_int
rate = lib.espeak_Initialize(1, 0, espeakng_loader.get_data_path().encode(), 0)  # 1 = RETRIEVAL
assert rate > 0, "init espeak échouée"
lib.espeak_SetVoiceByName(b"fr")
lib.espeak_SetParameter(1, 140, 0)   # vitesse (mots/min)
lib.espeak_SetParameter(3, 70, 0)    # hauteur
CB = ctypes.CFUNCTYPE(ctypes.c_int, ctypes.POINTER(ctypes.c_short), ctypes.c_int, ctypes.c_void_p)
chunks = []
def _cb(wav, n, ev):
    if wav and n > 0:
        chunks.append(np.ctypeslib.as_array(wav, shape=(n,)).copy())
    return 0
cb = CB(_cb)
lib.espeak_SetSynthCallback(cb)

out = sys.argv[1]
os.makedirs(out, exist_ok=True)
for name, text in LINES.items():
    chunks.clear()
    data = text.encode("utf-8")
    lib.espeak_Synth(data, len(data) + 1, 0, 0, 0, 1, None, None)  # espeakCHARS_UTF8 = 1
    lib.espeak_Synchronize()
    pcm = np.concatenate(chunks) if chunks else np.zeros(1, dtype=np.int16)
    with tempfile.NamedTemporaryFile(suffix=".wav", delete=False) as t:
        w = wave.open(t.name, "wb"); w.setnchannels(1); w.setsampwidth(2); w.setframerate(rate)
        w.writeframes(pcm.astype(np.int16).tobytes()); w.close()
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", t.name, "-af", "loudnorm=I=-16:TP=-1.5",
                    "-ac", "1", "-ar", "44100", "-c:a", "libvorbis", "-q:a", "5",
                    os.path.join(out, name + ".ogg")], check=True)
    os.unlink(t.name)
    print(name, round(len(pcm) / rate, 2), "s")
