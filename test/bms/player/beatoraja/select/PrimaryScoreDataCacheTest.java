package bms.player.beatoraja.select;

import bms.model.*;
import bms.player.beatoraja.*;
import bms.player.beatoraja.play.*;
import bms.player.beatoraja.song.SongData;
import java.nio.file.*;
import java.util.List;

public final class PrimaryScoreDataCacheTest {
    public static void main(String[] args) throws Exception {
        var directory = Files.createTempDirectory("primary-select-");
        var file = directory.resolve("song.bme");
        Files.writeString(file, "#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00119:01\n#00219:01\n");
        var model = ChartDecoder.getDecoder(file).decode(new ChartInformation(file, 0, null));
        var song = new SongData(model, false);
        var config = new Config(); config.setPlayerpath(directory.toString()); config.setPlayername("test");
        Files.createDirectories(directory.resolve("test"));
        var data = new PlayDataAccessor(config);
        var standard = new ScoreData(model.getMode());
        standard.setSha256(model.getSHA256()); standard.setNotes(2); standard.setPassnotes(2);
        standard.setEgr(2); standard.setClear(ClearType.Easy.id);
        data.writeScoreData(standard, model, 0, true);
        data.writeRuleAttempt(SecondaryScoringRule.LR2, new PlayDataAccessor.ScoreAttempt(model.getSHA256(), 0,
                PlayDataAccessor.ScoreOutcome.FINISHED, 2, 2, 2, 0, ClearType.Perfect, AbstractGrooveGauge.NORMAL,
                100, List.of(2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)), true);
        var player = new PlayerConfig(); player.setGauge(AbstractGrooveGauge.NORMAL);
        var cache = new PrimaryScoreDataCache(data, player);
        check(cache.readScoreData(song, 0).getExscore() == 2, "Default selection shows canonical beatoraja score");
        player.setPrimaryScoringRule(Mode.BEAT_7K, SecondaryScoringRule.LR2);
        var nativeBest = cache.readScoreData(song, 0);
        check(nativeBest.getExscore() == 4 && nativeBest.getClear() == ClearType.Perfect.id, "Selected rule owns lamp and best score");
        int context = cache.selectionContext();
        player.setKeyModeConvert(bms.player.beatoraja.pattern.KeyModeConvert.SEVEN_TO_NINE.id()); player.setSevenToNinePattern(1);
        check(cache.selectionContext() != context && cache.readScoreData(song, 0).getExscore() == 2,
                "Key-mode conversion invalidates selector context and uses beatoraja fallback");
        player.setKeyModeConvert(bms.player.beatoraja.pattern.KeyModeConvert.OFF.id());
        cache.clear();
        cache.readScoreDatas((s, score) -> check(score.getExscore() == 4, "Bulk song loading uses selected rule"), new SongData[]{song}, 0);
        player.setGauge(AbstractGrooveGauge.EXHARD);
        check(cache.readScoreData(song, 0).getExscore() == 4, "EXHARD stays on native LR2 best score");
        player.setGauge(AbstractGrooveGauge.ASSISTEASY);
        check(cache.readScoreData(song, 0).getExscore() == 2, "Unsupported gauge changes cache identity and falls back to beatoraja");
        player.setGauge(AbstractGrooveGauge.NORMAL);
        player.setPrimaryScoringRule(Mode.BEAT_7K, SecondaryScoringRule.LR2);
        var holdFile = directory.resolve("hold.bme");
        Files.writeString(holdFile, "#PLAYER 1\n#BPM 120\n#RANK 2\n#TOTAL 400\n#WAV01 tap.wav\n#00159:0101\n#00219:01\n");
        var hold = new SongData(ChartDecoder.getDecoder(holdFile).decode(new ChartInformation(holdFile, 0, null)), false);
        check(cache.readScoreData(hold, 0) == null && cache.scoringInfo(hold, 0).notes() == 2
                && cache.scoringInfo(hold, 0).maximumScore() == 4, "Unplayed LR2 LN chart has scoring notes and maximum without a best");
        var selector = bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate(MusicSelector.class);
        var manager = bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate(BarManager.class);
        manager.currentsongs = new bms.player.beatoraja.select.bar.Bar[]{new bms.player.beatoraja.select.bar.SongBar(hold)};
        bms.player.beatoraja.input.KeyboardQueueTestSupport.set(selector, MusicSelector.class, "manager", manager);
        bms.player.beatoraja.input.KeyboardQueueTestSupport.set(selector, MusicSelector.class, "config", player);
        bms.player.beatoraja.input.KeyboardQueueTestSupport.set(selector, MusicSelector.class, "scorecache", cache);
        bms.player.beatoraja.input.KeyboardQueueTestSupport.set(selector, MainState.class, "score", new ScoreDataProperty());
        var holdBar = manager.currentsongs[0];
        var holdBest = new ScoreData(Mode.BEAT_7K); holdBest.setNotes(2); holdBest.setEpg(2); holdBar.setScore(holdBest);
        check(bms.player.beatoraja.skin.property.FloatPropertyFactory.getFloatProperty(140).get(selector) == 1,
                "Selection PG rate uses the score's own note count");
        holdBest.setNotes(0);
        check(bms.player.beatoraja.skin.property.FloatPropertyFactory.getFloatProperty(140).get(selector) == 0,
                "Empty score produces a finite zero judge rate");
        holdBar.setScore(null);
        check(!selector.canCompareRival(holdBar), "Native-rule bar cannot show a beatoraja rival lamp");
        player.setGauge(AbstractGrooveGauge.EXHARD);
        check(!selector.canCompareRival(holdBar), "EXHARD native-rule bar cannot show a beatoraja rival lamp");
        player.setGauge(AbstractGrooveGauge.ASSISTEASY);
        check(selector.canCompareRival(holdBar), "Fallback bar can show the compatible beatoraja rival lamp");
        player.setGauge(AbstractGrooveGauge.NORMAL);
        check(bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1011).get(selector).equals("Lunatic Rave 2")
                && bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1012).get(selector).equals("Lunatic Rave 2")
                && bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1013).get(selector).equals("Lunatic Rave 2"),
                "Selection strings expose the planned primary, displayed rule and configured rule");
        player.setGauge(AbstractGrooveGauge.EXHARD);
        check(bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1011).get(selector).equals("Lunatic Rave 2")
                && bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1012).get(selector).equals("Lunatic Rave 2")
                && bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1013).get(selector).equals("Lunatic Rave 2"),
                "EXHARD selection strings stay on native Lunatic Rave 2");
        player.setGauge(AbstractGrooveGauge.ASSISTEASY);
        check(bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1011).get(selector).equals("beatoraja")
                && bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1013).get(selector).equals("Lunatic Rave 2"),
                "Selection rule names follow the same fallback as the score cache");
        player.setGauge(AbstractGrooveGauge.NORMAL);
        check(bms.player.beatoraja.skin.property.IntegerPropertyFactory.getIntegerProperty(bms.player.beatoraja.skin.SkinProperty.NUMBER_TOTALNOTES).get(selector) == 2
                && bms.player.beatoraja.skin.property.IntegerPropertyFactory.getIntegerProperty(bms.player.beatoraja.skin.SkinProperty.NUMBER_MAXSCORE).get(selector) == 4,
                "Selection skin properties use chart scoring metadata when no best exists");
        player.setGauge(AbstractGrooveGauge.EXHARD);
        check(cache.scoringInfo(hold, 0).maximumScore() == 4, "EXHARD unplayed scoring metadata stays on LR2");
        player.setGauge(AbstractGrooveGauge.ASSISTEASY);
        check(cache.scoringInfo(hold, 0).maximumScore() == 4, "Unplayed scoring metadata follows beatoraja fallback");
        manager.currentsongs = new bms.player.beatoraja.select.bar.Bar[]{new bms.player.beatoraja.select.bar.GradeBar(new CourseData())};
        check(bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1011).get(selector).equals("beatoraja")
                && bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1013).get(selector).equals("Lunatic Rave 2"),
                "Empty course selection falls back to beatoraja while exposing configured LR2 rule");
        var eligibleCourse = new CourseData();
        eligibleCourse.setName("EligibleLr2Course");
        eligibleCourse.setSong(new SongData[]{song});
        eligibleCourse.setConstraint(new CourseData.CourseDataConstraint[0]);
        player.setGauge(AbstractGrooveGauge.NORMAL);
        manager.currentsongs = new bms.player.beatoraja.select.bar.Bar[]{new bms.player.beatoraja.select.bar.GradeBar(eligibleCourse)};
        check(bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1011).get(selector).equals("Lunatic Rave 2")
                && bms.player.beatoraja.skin.property.StringPropertyFactory.getStringProperty(1013).get(selector).equals("Lunatic Rave 2"),
                "Eligible LR2 course selection stays on native Lunatic Rave 2");
        var skin = new SkinBar(0);
        var ownLamp = bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate(bms.player.beatoraja.skin.SkinImage.class);
        skin.setPlayerLamp(ClearType.Normal.id, ownLamp);
        check(BarRenderer.getPlayerLamp(skin, ClearType.Normal.id, true) == ownLamp
                && BarRenderer.getPlayerLamp(skin, ClearType.Normal.id, false) == ownLamp,
                "Own lamp remains available with a rival-only image bank, regardless of rival visibility");
        var normalLamp = bms.player.beatoraja.input.KeyboardQueueTestSupport.allocate(bms.player.beatoraja.skin.SkinImage.class);
        skin.setLamp(ClearType.Normal.id, normalLamp);
        check(BarRenderer.getPlayerLamp(skin, ClearType.Normal.id, true) == ownLamp
                && BarRenderer.getPlayerLamp(skin, ClearType.Normal.id, false) == normalLamp,
                "Each layout retains its player lamp when both image banks exist");
        System.out.println("PrimaryScoreDataCacheTest passed (lamps, personal bests, bulk/cache switching and fallback)");
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
