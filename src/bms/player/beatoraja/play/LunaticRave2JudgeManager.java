package bms.player.beatoraja.play;

import java.util.Arrays;
import java.util.Comparator;

import bms.model.*;
import bms.player.beatoraja.*;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.JudgeEventQueue;
import bms.player.beatoraja.input.JudgeEventQueue.Batch;

/**
 * The experimental LunaticRave2 judgment engine for eligible single-song and course play.
 * It advances in chart milliseconds as LR2 polls: each millisecond visits the lanes in a fixed order,
 * and a lane settles at most one expired scorable note per visit. Milliseconds in which nothing is due are skipped.
 */
final class LunaticRave2JudgeManager extends AbstractJudgeManager {
	private static final int EVENT_BITS = 14;
	private static final int EVENT_MASK = (1 << EVENT_BITS) - 1;
	private Lr2Lane[] pollLanes;
	private long[] events;
	private long[] legacyTimes;
	private boolean[] legacyPressed;
	private volatile long processedMs;
	private volatile boolean failed;
	private Lr2Lane[] states;
	private LunaticRave2Rules rules;
	@Override public int[] getTimingJudgeArea() { return rules.judgeArea(); }

	LunaticRave2JudgeManager(BMSPlayer main) {
		super(main);
	}

	LunaticRave2JudgeManager(BMSPlayer main, AbstractGrooveGauge scoringGauge) {
		super(main, scoringGauge);
	}

	@Override
	BMSPlayerRule ruleFor(Mode mode) {
		return BMSPlayerRule.LunaticRave2;
	}

	@Override
	JudgeAlgorithm judgeAlgorithm(PlayerResource resource) {
		return JudgeAlgorithm.Lowest;
	}

	@Override
	LaneState[] initLanes(LaneProperty property, Lane[] lanes) {
		states = new Lr2Lane[lanes.length];
		for (int i = 0; i < lanes.length; i++) states[i] = new Lr2Lane(i, property, lanes[i]);
		return states;
	}

	@Override
	void initRule(BMSModel model, PlayerResource resource, JudgeProperty rule,
			int judgerank, int[] keyRates, int[] scratchRates) {
		rules = resolveRules(model, resource);
		long marginUs = resource.getMarginTime() * 1_000;
		BMSPlayerRule.ChartParameters params = resource.getChartRuleParameters();
		LunaticRave2NoteTimes noteTimes = params != null && params.noteTimes() != null
				? params.noteTimes() : LunaticRave2NoteTimes.NONE;
		for (Lr2Lane state : states) {
			state.scorableNoteTimes = new long[state.scorableNotes.length];
			state.scorableEndTimes = new long[state.scorableNotes.length];
			for (int i = 0; i < state.scorableNotes.length; i++) {
				Note n = state.scorableNotes[i];
				state.scorableNoteTimes[i] = noteTimes.get(n.getMicroTime(), marginUs);
				if (n instanceof LongNote ln && ln.getPair() != null) {
					state.scorableEndTimes[i] = noteTimes.get(ln.getPair().getMicroTime(), marginUs);
				}
			}
			state.mineTimes = new long[state.mines.length];
			for (int i = 0; i < state.mines.length; i++) {
				state.mineTimes[i] = noteTimes.get(state.mines[i].getMicroTime(), marginUs);
			}
		}
		processedMs = -1;
		failed = false;
		pollLanes = states.clone();
		Arrays.sort(pollLanes, Comparator.comparingInt(lane -> lane.player * 10 + lane.offset));
		events = new long[eventBatch.keys.length + keyassign.length];
		legacyTimes = new long[keyassign.length];
		legacyPressed = new boolean[keyassign.length];
	}

	static LunaticRave2Rules resolveRules(BMSModel model, PlayerResource resource) {
		BMSPlayerRule.ChartParameters params = resource.getChartRuleParameters();
		if (params == null) {
			params = new BMSPlayerRule.ChartParameters(2, 0, LunaticRave2NoteTimes.NONE, false);
		}
		int notes = model.getTotalNotes();
		boolean nonstopSubsequent = resource.getCourseBMSModels() != null
				&& resource.isLr2NonstopCourse()
				&& resource.getCourseIndex() > 0;
		LunaticRave2Rules resolved;
		if (!nonstopSubsequent) {
			resolved = LunaticRave2Rules.forJudgeTable(params, notes, LunaticRave2Rules.JudgeTable.LOAD, 0);
		} else if (params.rankDeclared()) {
			resolved = LunaticRave2Rules.forJudgeTable(params, notes, LunaticRave2Rules.JudgeTable.EVENT, 0);
		} else if (resource.hasLr2LastStageJudge()) {
			LunaticRave2Rules.JudgeTable inheritedTable = resource.isLr2LastStageEventTable()
					? LunaticRave2Rules.JudgeTable.EVENT : LunaticRave2Rules.JudgeTable.LOAD;
			BMSPlayerRule.ChartParameters inheritedParams = new BMSPlayerRule.ChartParameters(
					resource.getLr2LastStageRank(), params.total(), params.noteTimes(), false);
			resolved = LunaticRave2Rules.forJudgeTable(inheritedParams, notes, inheritedTable, 0);
		} else {
			resolved = LunaticRave2Rules.forJudgeTable(params, notes, LunaticRave2Rules.JudgeTable.LOAD, 0);
		}
		if (resource.getCourseBMSModels() != null && resource.isLr2NonstopCourse()) {
			resource.recordLr2StageJudge(resolved.judgeTable() == LunaticRave2Rules.JudgeTable.EVENT, resolved.effectiveRank());
		} else {
			resource.resetLr2StageJudgeState();
		}
		return resolved;
	}

	@Override
	void processInput(long mtime, BMSPlayerInputProcessor input, JudgeEventQueue queue) {
		if (failed) return;
		long nowMs = mtime / 1_000;
		int count = packQueue(nowMs, eventBatch);
		for (int key = 0; key < keyassign.length; key++) {
			if (queue.isQueued(key) || keyassign[key] < 0) continue;
			long time = input.getKeyChangedTime(key);
			if (time == Long.MIN_VALUE) continue;
			events[count++] = packLegacy(nowMs, key, time, input.getKeyState(key));
		}
		processBatch(nowMs, eventBatch, count, input, queue);
	}

	void processCapturedInput(long mtime, Batch batch, int[] keys, long[] times, boolean[] pressed, int size) {
		if (failed) return;
		long nowMs = mtime / 1_000;
		int count = packQueue(nowMs, batch);
		for (int i = 0; i < size; i++) {
			int key = keys[i];
			if (keyassign[key] >= 0) events[count++] = packLegacy(nowMs, key, times[i], pressed[i]);
		}
		processBatch(nowMs, batch, count, null, null);
	}

	long processedThroughUs(long mtime) {
		return failed ? processedMs * 1_000 : mtime;
	}

	@Override
	ClearType getCompletedComboClear() {
		var score = getScoreData();
		if (score.getNotes() <= 0 || score.getCombo() != score.getNotes()) return null;
		if (!gauge().isQualified() || score.getJudgeCount(2) > 0) return ClearType.FullCombo;
		return score.getJudgeCount(1) == 0 ? ClearType.Max : ClearType.Perfect;
	}

	@Override
	void processKeyEvent(int key, long pmtime, boolean pressed, long mtime) {
		if (key >= 0 && key < keyassign.length && keyassign[key] >= 0) {
			processLunaticRave2Event(states[keyassign[key]], key, pressed, pmtime, mtime,
					main.resource.getConfig().getAudioConfig().getKeyvolume());
		}
	}

	@Override
	void finishTime(long mtime) {
		if (!failed) advanceThrough(mtime / 1_000, main.resource.getConfig().getAudioConfig().getKeyvolume());
	}

	@Override
	PlayEnd playEnd(long playMs, long endMs) {
		long processed = processedMs;
		if (failed) return PlayEnd.FAILED;
		return playMs > endMs && processed > endMs ? PlayEnd.FINISHED : PlayEnd.PLAYING;
	}

	private int packQueue(long nowMs, Batch batch) {
		int count = 0;
		// Pack the chart millisecond and source index to retain FIFO order within each lane.
		for (int i = 0; i < batch.size; i++) {
			int key = batch.keys[i];
			if (key >= keyassign.length || keyassign[key] < 0) continue;
			events[count++] = (Math.min(nowMs, batch.times[i] / 1_000) << EVENT_BITS) | i;
		}
		return count;
	}

	private long packLegacy(long nowMs, int key, long time, boolean pressed) {
		legacyTimes[key] = time;
		legacyPressed[key] = pressed;
		return (Math.min(nowMs, time / 1_000) << EVENT_BITS) | (eventBatch.keys.length + key);
	}

	private void processBatch(long nowMs, Batch batch, int count, BMSPlayerInputProcessor input, JudgeEventQueue queue) {
		Arrays.sort(events, 0, count);
		float volume = main.resource.getConfig().getAudioConfig().getKeyvolume();
		for (int from = 0; from < count && !failed;) {
			long tick = events[from] >> EVENT_BITS;
			int to = from + 1;
			while (to < count && (events[to] >> EVENT_BITS) == tick) to++;
			advanceThrough(tick - 1, volume);
			if (failed) return;
			for (Lr2Lane lane : pollLanes) {
				boolean visited = false;
				for (int i = from; i < to; i++) {
					int index = (int) events[i] & EVENT_MASK;
					boolean queued = index < batch.keys.length;
					int key = queued ? batch.keys[index] : index - batch.keys.length;
					if (keyassign[key] != lane.lane) continue;
					boolean pressed = queued ? batch.pressed[index] : legacyPressed[key];
					if (queued && queue != null) queue.apply(key, pressed);
					// A press, or the release of a held LN, uses up this visit to the lane.
					visited |= pressed || lane.processing != null && lane.sckey < 0;
					beginKeyLog(key, pressed);
					processLunaticRave2Event(lane, key, pressed, tick * 1_000, tick * 1_000, volume);
					endKeyLog(key, tick * 1_000, pressed);
					if (input != null) input.clearQueuedInputTime(key, queued ? batch.times[index] : legacyTimes[key], pressed);
				}
				if (!visited) settleLunaticRave2Lane(lane, tick, volume);
			}
			completeTick(tick);
			from = to;
		}
		advanceThrough(nowMs, volume);
	}

	private void advanceThrough(long throughMs, float volume) {
		while (!failed && processedMs < throughMs) {
			long nextMs = Long.MAX_VALUE;
			for (Lr2Lane lane : pollLanes) {
				if (lane.processing != null) {
					nextMs = Math.min(nextMs, lane.releasetime != Long.MIN_VALUE
							? lane.releasetime / 1_000 + 1
							: LunaticRave2Rules.longNoteEndMs(lane.processingEndUs));
				} else if (lane.nextNote < lane.scorableNotes.length) {
					Note note = lane.scorableNotes[lane.nextNote];
					nextMs = Math.min(nextMs, rules.missAtMs(lane.scorableNoteTimes[lane.nextNote], note instanceof LongNote));
				}
				if (lane.nextMine < lane.mines.length) {
					nextMs = Math.min(nextMs, lane.mineTimes[lane.nextMine] / 1_000 + 1);
				}
			}
			// Notes left over from an earlier visit are settled one millisecond at a time.
			nextMs = Math.max(nextMs, processedMs + 1);
			if (nextMs > throughMs) {
				processedMs = throughMs;
				return;
			}
			for (Lr2Lane lane : pollLanes) settleLunaticRave2Lane(lane, nextMs, volume);
			completeTick(nextMs);
		}
	}

	private void completeTick(long tick) {
		// Only latch a terminal failure when auto shift cannot keep the song running.
		failed = main.resource.getScoringConfig().getGaugeAutoShift() == PlayerConfig.GAUGEAUTOSHIFT_NONE
				&& gauge().isFailed();
		processedMs = Math.max(processedMs, tick);
	}

	private void processLunaticRave2Event(Lr2Lane state, int key, boolean pressed, long inputUs, long nowUs, float volume) {
		long inputMs = inputUs / 1_000;
		boolean wasProcessing = state.processing != null;
		// Settle any mine crossed before this key edge while lr2Held still reflects the pre-edge state.
		flushDueMines(state, nowUs, volume);
		if (state.processing != null && state.releasetime != Long.MIN_VALUE && state.releasetime != inputUs) {
			releaseLunaticRave2LongNote(state, state.releasetime / 1_000, nowUs);
		}
		if (pressed) {
			while (state.nextNote < state.scorableNotes.length) {
				Note note = state.scorableNotes[state.nextNote];
				long noteUs = state.scorableNoteTimes[state.nextNote];
				if (!rules.isLate(inputMs, noteUs, note instanceof LongNote)) break;
				state.nextNote++;
				updateMicro(state, note, nowUs, 4, noteUs - inputMs * 1_000, true);
			}
		}
		if (state.processing != null && inputMs >= LunaticRave2Rules.longNoteEndMs(state.processingEndUs)) {
			finishLunaticRave2LongNote(state, nowUs, false);
		}
		int direction = key == state.laneassign[0] ? 1 : 2;
		boolean wasHeld = (state.lr2Held & direction) != 0;
		if (pressed) state.lr2Held |= direction;
		else state.lr2Held &= ~direction;
		if (state.sckey >= 0) {
			// Both scratch directions feed one lane. Resolve a same-timestamp handoff before releasing the LN.
			if (pressed) {
				state.releasetime = Long.MIN_VALUE;
			} else {
				if (wasHeld && state.lr2Held == 0 && state.processing != null) state.releasetime = inputUs;
			}
		}
		if (pressed) {
			if (state.processing == null) {
				if (!wasProcessing || state.nextNote < state.scorableNotes.length || state.nextMine < state.mines.length) {
					processLunaticRave2Press(state, inputMs, nowUs, volume);
				}
			}
			if (!isHeadless()) main.getKeyinput().inputKeyOn(state.lane);
		} else if (state.sckey < 0 && state.processing != null) {
			releaseLunaticRave2LongNote(state, inputMs, nowUs);
		}
	}

	private void playKeysoundOnly(Lr2Lane state, float volume) {
		playKeySound(state.nextNote < state.scorableNotes.length
				? state.scorableNotes[state.nextNote] : state.lastScorableNote, volume);
	}

	private void processLunaticRave2Press(Lr2Lane state, long inputMs, long nowUs, float volume) {
		while (state.nextMine < state.mines.length) {
			MineNote mine = state.mines[state.nextMine];
			if (!rules.isMinePress(inputMs, state.mineTimes[state.nextMine])) break;
			state.nextMine++;
			if (mine.getDamage() > 0) {
				hitLunaticRave2Mine(state, mine, volume);
			}
		}
		if (state.nextNote >= state.scorableNotes.length) {
			playKeysoundOnly(state, volume);
			return;
		}
		boolean chained = false;
		do {
			Note note = state.scorableNotes[state.nextNote];
			long noteUs = state.scorableNoteTimes[state.nextNote];
			long earlyMs = noteUs / 1_000 - inputMs;
			boolean longNoteHead = !chained && note instanceof LongNote;
			if (rules.isLate(inputMs, noteUs, longNoteHead)) {
				state.nextNote++;
				updateMicro(state, note, nowUs, 4, noteUs - inputMs * 1_000, true);
				return;
			}
			int result = rules.judge(earlyMs);
			if (result < 0) {
				if (!chained) playKeysoundOnly(state, volume);
				return;
			}
			boolean consumed = result < 4;
			playKeySound(note, volume);
			if (!chained && consumed && note instanceof LongNote ln) {
				long endUs = state.scorableEndTimes[state.nextNote];
				state.nextNote++;
				state.processing = ln.getPair();
				state.processingEndUs = endUs;
				state.lnstartJudge = result;
				state.lnstartDuration = earlyMs * 1_000;
				if (!isHeadless()) {
					applyAutoJudgeCalibration(result, earlyMs * 1_000);
				}
				if (result <= 2) {
					setLaneJudgement(state, 8);
					if (!isHeadless()) main.timer.setTimerOn(state.timerHold);
				}
				return;
			}
			if (consumed) state.nextNote++;
			updateMicro(state, note, nowUs, result, earlyMs * 1_000, consumed, true, true);
			if (result != 3) return;
			chained = true;
		} while (state.nextNote < state.scorableNotes.length
				&& LunaticRave2Rules.canChainBad(state.scorableNoteTimes[state.nextNote] / 1_000 - inputMs));
	}

	private void playKeySound(Note note, float volume) {
		if (!isHeadless() && note != null) keysound.play(note, volume, 0);
	}

	private void releaseLunaticRave2LongNote(Lr2Lane state, long releaseMs, long nowUs) {
		finishLunaticRave2LongNote(state, nowUs,
				rules.isEarlyLongNoteRelease(state.processingEndUs, releaseMs));
	}

	private void finishLunaticRave2LongNote(Lr2Lane state, long nowUs, boolean earlyRelease) {
		LongNote head = state.processing.getPair();
		state.processing = null;
		state.releasetime = Long.MIN_VALUE;
		if (!isHeadless()) main.timer.setTimerOff(state.timerHold);
		if (earlyRelease && !isHeadless()) keysound.stop(head);
		updateMicro(state, head, nowUs, earlyRelease ? 3 : state.lnstartJudge, state.lnstartDuration, true, true, false);
	}

	private void hitLunaticRave2Mine(Lr2Lane state, MineNote mine, float volume) {
		mine.setState(1);
		// One POOR (recorded in late/lms, keeping fast/ems strictly for empty POORs) without consuming a scorable note, breaking combo, or applying the empty-POOR gauge delta.
		getScoreData().addJudgeCount(5, false, 1);
		gauge().applyMine(mine.getDamage());
		playKeySound(mine, volume);
	}

	private void flushDueMines(Lr2Lane state, long nowUs, float volume) {
		while (state.nextMine < state.mines.length) {
			MineNote mine = state.mines[state.nextMine];
			if (nowUs <= state.mineTimes[state.nextMine]) break;
			state.nextMine++;
			if (mine.getDamage() > 0 && state.lr2Held != 0) {
				hitLunaticRave2Mine(state, mine, volume);
			}
		}
	}

	/** Visits a lane without a new press: settles due mines, ends a held LN, or settles the first expired note. */
	private void settleLunaticRave2Lane(Lr2Lane state, long nowMs, float volume) {
		long nowUs = nowMs * 1_000;
		flushDueMines(state, nowUs, volume);
		if (state.processing != null) {
			if (state.releasetime != Long.MIN_VALUE) {
				releaseLunaticRave2LongNote(state, state.releasetime / 1_000, nowUs);
			} else if (nowMs >= LunaticRave2Rules.longNoteEndMs(state.processingEndUs)) {
				finishLunaticRave2LongNote(state, nowUs, false);
			}
			return;
		}
		if (state.nextNote >= state.scorableNotes.length) return;
		Note note = state.scorableNotes[state.nextNote];
		long noteUs = state.scorableNoteTimes[state.nextNote];
		if (rules.isLate(nowMs, noteUs, note instanceof LongNote)) {
			state.nextNote++;
			updateMicro(state, note, nowUs, 4, noteUs - nowUs, true);
		}
	}

	private static final class Lr2Lane extends LaneState {
		final Note[] scorableNotes;
		final MineNote[] mines;
		final Note lastScorableNote;
		/** Times of the scorable notes, LN ends, and mines as LR2 judges them, by index. */
		long[] scorableNoteTimes;
		long[] scorableEndTimes;
		long[] mineTimes;
		long processingEndUs;
		int nextNote;
		int nextMine;
		int lr2Held;

		Lr2Lane(int lane, LaneProperty property, Lane lanemodel) {
			super(lane, property, lanemodel);
			Note[] all = lanemodel.getNotes();
			int scorableCount = 0;
			int mineCount = 0;
			for (Note n : all) {
				if (n instanceof MineNote) {
					mineCount++;
				} else if (!(n instanceof LongNote ln && ln.isEnd())) {
					scorableCount++;
				}
			}
			scorableNotes = new Note[scorableCount];
			mines = new MineNote[mineCount];
			int si = 0;
			int mi = 0;
			for (Note n : all) {
				if (n instanceof MineNote mine) {
					mines[mi++] = mine;
				} else if (!(n instanceof LongNote ln && ln.isEnd())) {
					scorableNotes[si++] = n;
				}
			}
			lastScorableNote = scorableCount > 0 ? scorableNotes[scorableCount - 1] : null;
		}
	}
}
