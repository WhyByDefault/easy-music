"""仅由隔离的真实 AudioRelay 加载，无外部资源。"""
import wave

from audiorelay import ProviderDownloadResult, ProviderSearchResult, SourceTrack
from audiorelay.models import ParsePlaylistResponse, PlaylistTrackItem


class Synthetic:
    name = "synthetic"
    sources = ["fixture"]
    platforms = ["fixture"]

    def __init__(self, config):
        pass

    def search(self, query, *, page=1):
        items = [SourceTrack(source="fixture", identifier=query, song_name=query,
                             singers="P0", format="wav", raw=query)]
        return ProviderSearchResult(items=items, has_more=False)

    def download(self, track, target_dir):
        path = target_dir / "test.wav"
        with wave.open(str(path), "wb") as output:
            output.setparams((1, 2, 8000, 0, "NONE", ""))
            output.writeframes(bytes([len(track.song_name), 1, 0, 0]) * 4000)
        if track.song_name == "Rain":
            path.with_suffix(".lrc").write_text("[00:00]雨")
        return ProviderDownloadResult(audio_path=path, track=track)

    def can_parse(self, raw_input):
        return raw_input == "fixture"

    def parse(self, raw_input):
        return ParsePlaylistResponse(platform="fixture", sourceUrl=raw_input, title="P0",
                                     totalCount=3, truncated=False, tracks=[
            PlaylistTrackItem(index=i, title=t, artists=["P0"])
            for i, t in enumerate(["Rain", "Cloud", "Sky"])])
