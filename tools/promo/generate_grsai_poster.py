"""Use the installed grsai skill's official client; keep credentials out of repo."""
from pathlib import Path
import argparse,subprocess,sys

ROOT=Path(__file__).resolve().parents[2]
parser=argparse.ArgumentParser()
parser.add_argument('--portrait',action='store_true')
args=parser.parse_args()
prompt=(ROOT/('tools/promo/grsai-poster-portrait-prompt.txt' if args.portrait else 'tools/promo/grsai-poster-prompt.txt')).read_text(encoding='utf-8')
client=Path.home()/'.agents/skills/grsai/scripts/grsai.py'
out=ROOT/('build/promo-20261201/grsai-poster-portrait-stage.png' if args.portrait else 'build/promo-20261201/grsai-poster-stage.png')
out.parent.mkdir(parents=True,exist_ok=True)
subprocess.run([sys.executable,str(client),'image','--model','nano-banana-2','--size','1152x2048' if args.portrait else '2048x1152','--prompt',prompt,'--out',str(out)],check=True)
