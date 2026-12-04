"""Check that the Dash VoNR query uses the named default used by this radio layer."""
import re
import sys
from pathlib import Path

source = Path(sys.argv[1])
provider = (source / 'device/xiaomi/dash/radio/provider/StandaloneRadioProvider.java').read_text()
ril = (source / 'frameworks/opt/telephony/src/java/com/android/internal/telephony/RIL.java').read_text()
query = ril.split('public void isVoNrEnabled(Message result, WorkSource workSource)', 1)[1].split('radioServiceInvokeHelper', 1)[0]
assert re.search(r'obtainRequest\(RIL_REQUEST_IS_VONR_ENABLED,\s*result,\s*getDefaultWorkSourceIfInvalid\(workSource\)\)', query)
assert re.search(r'if\s*\(workSource == null\)\s*\{\s*workSource = mRILDefaultWorkSource;', ril)
assert re.search(r'mRILDefaultWorkSource = new WorkSource\(context.getApplicationInfo\(\).uid,\s*context.getPackageName\(\)\)', ril)
assert re.search(r'phone\.isVoNrEnabled\(handler.obtainMessage\(1\), null\);', provider), 'VoNR provider must use the named radio default'
print('VoNR provider and radio attribution contract passed')
