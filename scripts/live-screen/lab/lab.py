"""Where things are. The lab is outside the repository (setup.sh): FM1_LAB, or ~/.cache/fm1-research."""
import os
from pathlib import Path

R = Path(os.environ.get('FM1_LAB') or Path.home() / '.cache/fm1-research')
HERE = Path(__file__).resolve().parent
CRATE = HERE.parents[2]
CAT = Path(os.environ.get('CAT') or R / 'tmp/catalog.json')
