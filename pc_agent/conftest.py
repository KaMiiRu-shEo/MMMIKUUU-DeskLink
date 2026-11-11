"""让 pytest 无论从仓库根还是 pc_agent 目录运行，都能 import 到顶层模块。"""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
