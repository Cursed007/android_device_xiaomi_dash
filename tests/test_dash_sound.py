# SPDX-License-Identifier: Apache-2.0
"""Check public Dash Parts resources and variant selection without a platform build."""
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

root = Path(__file__).resolve().parents[1]
audio = root / 'parts/src/com/xiaomi/settings/audio'
res = root / 'parts/res'
ns = '{http://schemas.android.com/apk/res/android}'
strings = {node.get('name'): node for node in ET.parse(res / 'values/dash_audio.xml').getroot()}
sound = next(node for node in ET.parse(res / 'xml/dash_parts.xml').getroot()
             if node.get(ns + 'key') == 'dash_audio')


class PublicSound(unittest.TestCase):
    def test_controls(self):
        self.assertEqual([n.get(ns + 'key') for n in sound], [
            'dash_mic_cleanup', 'dash_speaker_enhancement', 'dash_listen_cleanup', 'dash_call_boost'])
        self.assertEqual([strings[n.get(ns + 'title').split('/')[1]].text for n in sound], [
            'Microphone noise reduction', 'Speaker enhancement', 'Incoming voice cleanup', 'Call volume boost'])
        self.assertEqual([n.tag.split('.')[-1] for n in sound], ['ListPreference'] * 2 + ['SwitchPreferenceCompat', 'ListPreference'])
        self.assertTrue(all(n.get(ns + 'persistent') == 'false' for n in sound))
        items = [[item.text for item in strings[n.get(ns + 'entries').split('/')[1]]] for n in sound[:2]]
        self.assertEqual(items[0], ['Device default', 'Off', 'Low', 'Medium', 'High'])
        self.assertEqual(items[1][:4], ['Off', 'Mild (+1.5 dB)', 'Moderate (+3 dB)', 'Strong (+4.5 dB)'])
        self.assertEqual(len(items[1]), 6)
        for level, item in zip(('200%', '400%'), items[1][4:]):
            self.assertIn('Xiaomi ' + level, item)
            self.assertIn('experimental', item.lower())

    def test_call_routes(self):
        call = sound[-1]
        choices = strings[call.get(ns + 'entries').split('/')[1]]
        self.assertEqual([item.text for item in choices],
                         ['Off', 'Speakerphone only', 'Earpiece only', 'Speakerphone and earpiece'])
        self.assertIn('maximum', strings['dash_audio_wait_call_boost'].text)
        self.assertIn('loud', strings['dash_call_boost_dialog'].text)
        self.assertEqual(call.get(ns + 'dialogTitle'), '@string/dash_call_boost_dialog')

    def test_owner(self):
        for file in ('DashAudio.kt', 'AudioPreferences.kt'):
            self.assertNotIn('Build.IS_DEBUGGABLE', (audio / file).read_text())
        self.assertIn('ActivityManager.getCurrentUser() == UserHandle.USER_SYSTEM', (audio / 'DashAudio.kt').read_text())

    def test_policy_is_device_specific(self):
        factory = (root / 'audio/policy/DashAudioPolicy.cpp').read_text()
        self.assertIn('GetProperty("ro.product.device", "") == "dash"', factory)
        for gate in ('ro.debuggable', 'ro.build.type', 'userdebug'):
            self.assertNotIn(gate, factory)

    def test_public_audio_packages(self):
        mk = (root / 'device.mk').read_text()
        self.assertEqual(mk.count('ro.vendor.audio.meeting.mode='), 1)
        self.assertIn('PRODUCT_PACKAGES += libaudiopolicymanagercustom', mk)
        properties = ('meeting.mode=1', 'meeting.mode.type=2', 'volume_super_customsetstreamtype=true',
                      'volume_super_boost=true', 'supervolume.support=true', 'volume.boost.supportMtk=15', 'rx.css=true')
        for prop in properties:
            self.assertEqual(mk.count('ro.vendor.audio.' + prop), 1)
        depth = 0
        for line in mk.splitlines():
            if line.startswith(('ifeq', 'ifneq', 'ifdef', 'ifndef')):
                depth += 1
            if line.startswith('endif'):
                depth -= 1
            if 'libaudiopolicymanagercustom' in line or 'ro.vendor.audio.' in line:
                self.assertEqual(depth, 0, line)


if __name__ == '__main__':
    unittest.main()
