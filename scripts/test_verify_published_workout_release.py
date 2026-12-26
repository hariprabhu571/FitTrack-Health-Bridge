import hashlib
import unittest
from unittest.mock import patch

import verify_published_workout_release as release


class Response:
    status=200
    def __init__(self,url,data):
        self.url,self.data=url,data
    def __enter__(self):return self
    def __exit__(self,*_):return False
    def geturl(self):return self.url
    def read(self,limit):return self.data[:limit]


class PublishedReleaseTests(unittest.TestCase):
    def test_all_packs_are_downloaded_and_exact_bytes_rechecked(self):
        packs={"workout-pack-001.zip":b"one","workout-pack-002.zip":b"two"}
        meta={name:{"size":len(data),"sha256":hashlib.sha256(data).hexdigest()} for name,data in packs.items()}
        lock={"releaseTag":"fittrack-workout-media-v1-0123456789abcdef"}
        manifest={"packs":meta,"entries":{"exercise":{"pack":"workout-pack-001.zip"}}}
        seen={}
        class Opener:
            def open(self,request,timeout):
                assert request.get_method()=="GET"
                assert request.data is None and request.get_header("Authorization") is None
                name=request.full_url.rsplit("/",1)[1]
                seen[name]=request.full_url
                return Response(request.full_url,packs[name])
        def inspect(folder,m,derivative):
            self.assertEqual({p.name:p.read_bytes() for p in folder.iterdir()},packs)
            self.assertIs(m,manifest)
        with patch.object(release,"get_bootstrap",return_value=b"boot") as b, \
             patch.object(release,"verify_bootstrap",return_value=(manifest,{"derivative-manifest.json":b"{}"})), \
             patch.object(release.urllib.request,"build_opener",return_value=Opener()), \
             patch.object(release,"verify_release_assets",side_effect=inspect) as verify:
            release.verify_published(lock)
            b.assert_called_once_with(lock)
            verify.assert_called_once()
        self.assertEqual(set(seen),set(packs))

    def test_corrupt_pack_blocks_before_package_verification(self):
        name="workout-pack-001.zip"
        lock={"releaseTag":"fittrack-workout-media-v1-0123456789abcdef"}
        manifest={"packs":{name:{"size":3,"sha256":hashlib.sha256(b"one").hexdigest()}},"entries":{}}
        class Opener:
            def open(self,request,timeout):
                return Response(request.full_url,b"bad")
        with patch.object(release,"get_bootstrap",return_value=b"boot"), \
             patch.object(release,"verify_bootstrap",return_value=(manifest,{"derivative-manifest.json":b"{}"})), \
             patch.object(release.urllib.request,"build_opener",return_value=Opener()), \
             patch.object(release,"verify_release_assets") as verify:
            with self.assertRaises(AssertionError):
                release.verify_published(lock)
            verify.assert_not_called()


if __name__=="__main__":
    unittest.main()
