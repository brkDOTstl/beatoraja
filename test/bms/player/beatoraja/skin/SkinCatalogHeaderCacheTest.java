package bms.player.beatoraja.skin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.SkinConfig;

/**
 * Verifies dependency-aware safe header caching in {@link SkinCatalog} and {@link SkinHeader#copy()}:
 * 1) Warm cache hits across repeat discover() calls and cross-type filtering without re-parsing;
 * 2) Same-path, same-size, same-mtime byte swap invalidation (SHA-256 content verification);
 * 3) Lua 2-level require, dofile, dynamic string-concatenated io.open, missing->created & deleted->restored deps;
 * 4) JSON 2-level include edits (same size + same mtime), missing->created include, and wildcard include bypass;
 * 5) Non-deterministic Lua (math.random) bypass (never stale-cached);
 * 6) Complete mutable SkinHeader & CustomCategory item deep-copy isolation;
 * 7) .lr2skin never cached (live updates & 5K/10K aliases preserved for lr2skin-ext compatibility);
 * 8) Broken->fixed->broken->restored recovery, relative-vs-absolute path isolation, and kill-switch property.
 */
public final class SkinCatalogHeaderCacheTest {

	private static int checks;

	public static void main(String[] args) throws Exception {
		SkinCatalog.clearHeaderCache();
		verifyLuaDependencyTrackingAndSameMtimeSwaps();
		verifyJsonTwoLevelIncludeAndWildcardBypass();
		verifyNonDeterministicLuaBypass();
		verifyMutableHeaderDeepCopyIsolation();
		verifyLr2SkinNeverCachedAndAliasesPreserved();
		verifyBrokenRecoveryRelativeKeyIsolationAndKillSwitch();
		verifyMidScanConcurrentSaveNeverStaleCaches();
		verifyTemporaryFileLockNeverStaleCaches();
		System.out.println("SkinCatalogHeaderCacheTest passed checks=" + checks);
	}

	private static void verifyLuaDependencyTrackingAndSameMtimeSwaps() throws Exception {
		Path root = Files.createTempDirectory("skincatalog-lua-deps-");
		try {
			SkinCatalog.clearHeaderCache();
			Config cfg = new Config();
			Path skinDir = Files.createDirectories(root.resolve("lua_complex"));
			Files.writeString(skinDir.resolve("lvl2.lua"), "return { tag = 'V1' }\n");
			Files.writeString(skinDir.resolve("lvl1.lua"),
					"local l2 = require('lvl2')\nreturn { label = 'REQ_' .. l2.tag }\n");
			Files.writeString(skinDir.resolve("extra.lua"), "return 'DO_V1'\n");
			Files.writeString(skinDir.resolve("data_part.txt"), "IO_V1");
			Path luaSkin = skinDir.resolve("play7.luaskin");
			Files.writeString(luaSkin, """
					local l1 = require('lvl1')
					local ex = dofile('extra.lua')
					local f = io.open('data_' .. 'part.txt', 'r')
					local ioVal = f and f:read('*a') or 'NO_IO'
					if f then f:close() end
					local opt = io.open('optional_flag.txt', 'r')
					local optVal = opt and opt:read('*a') or 'NO_OPT'
					if opt then opt:close() end
					return {
					  type = 0,
					  name = l1.label .. '|' .. ex .. '|' .. ioVal .. '|' .. optVal,
					  author = 'tester',
					  w = 1280,
					  h = 720,
					  property = {
					    { name = 'OptA', item = { { name = 'Off', op = 900 }, { name = 'On', op = 901 } }, def = 'Off', category = 'Cat1' }
					  },
					  filepath = {
					    { name = 'Notes', path = 'notes/*.png', def = 'default', category = 'Cat1' }
					  },
					  offset = {
					    { name = 'Lift', id = 40, x = true, y = true, category = 'Cat1' }
					  },
					  category = {
					    { name = 'Cat1', item = { 'Cat1' } }
					  }
					}
					""");

			// 1) Cold discover -> miss=1, hit=0
			List<SkinHeader> r1 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			check(r1.size() == 1, "expected 1 lua skin");
			check("REQ_V1|DO_V1|IO_V1|NO_OPT".equals(r1.get(0).getName()), "initial name=" + r1.get(0).getName());
			check(SkinCatalog.getHeaderCacheMissesForTest() == 1 && SkinCatalog.getHeaderCacheHitsForTest() == 0,
					"first scan must be cache miss");

			// 2) Warm discover -> cache hit (0 extra misses)
			List<SkinHeader> r2 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			check(r2.size() == 1 && r2.get(0).getName().equals(r1.get(0).getName()), "warm hit matches");
			check(SkinCatalog.getHeaderCacheMissesForTest() == 1 && SkinCatalog.getHeaderCacheHitsForTest() == 1,
					"second scan must hit cache");

			// 3) Cross-type discover (MUSIC_SELECT) -> cache hit, filtered out cleanly without re-parsing
			List<SkinHeader> rSelect = SkinCatalog.discover(cfg, root, SkinType.MUSIC_SELECT);
			check(rSelect.isEmpty(), "PLAY_7KEYS lua skin must not match MUSIC_SELECT");
			check(SkinCatalog.getHeaderCacheMissesForTest() == 1 && SkinCatalog.getHeaderCacheHitsForTest() == 2,
					"cross-type scan must reuse cached header");

			// 4) Modify level-2 require dependency WITH EXACT SAME SIZE AND EXACT SAME MTIME!
			Path lvl2 = skinDir.resolve("lvl2.lua");
			FileTime origLvl2Time = Files.getLastModifiedTime(lvl2);
			long origLvl2Size = Files.size(lvl2);
			Files.writeString(lvl2, "return { tag = 'V2' }\n");
			Files.setLastModifiedTime(lvl2, origLvl2Time);
			check(Files.size(lvl2) == origLvl2Size && Files.getLastModifiedTime(lvl2).equals(origLvl2Time),
					"lvl2.lua must have identical size and mtime");
			List<SkinHeader> r3 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			check("REQ_V2|DO_V1|IO_V1|NO_OPT".equals(r3.get(0).getName()),
					"same-size same-mtime lvl2 require change must invalidate cache, got " + r3.get(0).getName());

			// 5) Modify dofile dependency with same size & same mtime
			Path extra = skinDir.resolve("extra.lua");
			FileTime origExtraTime = Files.getLastModifiedTime(extra);
			Files.writeString(extra, "return 'DO_V2'\n");
			Files.setLastModifiedTime(extra, origExtraTime);
			List<SkinHeader> r4 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			check("REQ_V2|DO_V2|IO_V1|NO_OPT".equals(r4.get(0).getName()),
					"same-size same-mtime dofile change must invalidate cache, got " + r4.get(0).getName());

			// 6) Modify dynamic io.open dependency with same size & same mtime
			Path ioFile = skinDir.resolve("data_part.txt");
			FileTime origIoTime = Files.getLastModifiedTime(ioFile);
			Files.writeString(ioFile, "IO_V2");
			Files.setLastModifiedTime(ioFile, origIoTime);
			List<SkinHeader> r5 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			check("REQ_V2|DO_V2|IO_V2|NO_OPT".equals(r5.get(0).getName()),
					"same-size same-mtime io.open change must invalidate cache, got " + r5.get(0).getName());

			// 7) Create previously missing optional_flag.txt -> invalidates cache immediately
			Path optFile = skinDir.resolve("optional_flag.txt");
			Files.writeString(optFile, "OPT_ON");
			List<SkinHeader> r6 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			check("REQ_V2|DO_V2|IO_V2|OPT_ON".equals(r6.get(0).getName()),
					"creating previously missing io.open file must invalidate cache, got " + r6.get(0).getName());

			// 8) Delete optional_flag.txt -> invalidates cache immediately, then restore -> invalidates again
			Files.delete(optFile);
			List<SkinHeader> r7 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			check("REQ_V2|DO_V2|IO_V2|NO_OPT".equals(r7.get(0).getName()),
					"deleting tracked io.open file must invalidate cache, got " + r7.get(0).getName());
			Files.writeString(optFile, "OPT_R2");
			List<SkinHeader> r8 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			check("REQ_V2|DO_V2|IO_V2|OPT_R2".equals(r8.get(0).getName()),
					"restoring tracked io.open file must invalidate cache, got " + r8.get(0).getName());
		} finally {
			deleteRecursively(root);
		}
	}

	private static void verifyJsonTwoLevelIncludeAndWildcardBypass() throws Exception {
		Path root = Files.createTempDirectory("skincatalog-json-deps-");
		try {
			SkinCatalog.clearHeaderCache();
			Config cfg = new Config();
			Path dir = Files.createDirectories(root.resolve("json_inc"));
			Path subDir = Files.createDirectories(dir.resolve("parts"));
			Path lvl2 = subDir.resolve("opt_leaf.json");
			Path lvl1 = subDir.resolve("props.json");
			Files.writeString(lvl2, """
					{ "name": "LeafV1", "item": [ { "name": "A1", "op": 910 }, { "name": "B1", "op": 911 } ], "def": "A1" }
					""");
			Files.writeString(lvl1, """
					[ { "include": "opt_leaf.json" }, { "include": "opt_missing.json" } ]
					""");
			Path jsonSkin = dir.resolve("select.json");
			Files.writeString(jsonSkin, """
					{
					  "type": 5,
					  "name": "JsonTwoLevel",
					  "author": "tester",
					  "w": 1280,
					  "h": 720,
					  "property": { "include": "parts/props.json" }
					}
					""");

			// 1) Cold load -> miss
			List<SkinHeader> j1 = SkinCatalog.discover(cfg, root, SkinType.MUSIC_SELECT);
			check(j1.size() == 1, "expected 1 json skin");
			check(j1.get(0).getCustomOptions().length >= 1
					&& "LeafV1".equals(j1.get(0).getCustomOptions()[0].name),
					"initial nested JSON include must load LeafV1");

			// 2) Warm hit (select.json + non-skin JSON object parts/opt_leaf.json + JSON array fragment parts/props.json all hit cache)
			long hitsBefore = SkinCatalog.getHeaderCacheHitsForTest();
			List<SkinHeader> j2 = SkinCatalog.discover(cfg, root, SkinType.MUSIC_SELECT);
			check(SkinCatalog.getHeaderCacheHitsForTest() == hitsBefore + 3,
					"second JSON scan must hit cache for select.json + opt_leaf.json + props.json, delta="
							+ (SkinCatalog.getHeaderCacheHitsForTest() - hitsBefore));
			check("LeafV1".equals(j2.get(0).getCustomOptions()[0].name), "cached JSON include matches");

			// 3) Same-size, same-mtime edit on 2nd-level JSON include!
			FileTime origLeafTime = Files.getLastModifiedTime(lvl2);
			long origLeafSize = Files.size(lvl2);
			Files.writeString(lvl2, """
					{ "name": "LeafV2", "item": [ { "name": "A2", "op": 910 }, { "name": "B2", "op": 911 } ], "def": "A2" }
					""");
			Files.setLastModifiedTime(lvl2, origLeafTime);
			check(Files.size(lvl2) == origLeafSize && Files.getLastModifiedTime(lvl2).equals(origLeafTime),
					"opt_leaf.json must have identical size and mtime");
			List<SkinHeader> j3 = SkinCatalog.discover(cfg, root, SkinType.MUSIC_SELECT);
			check("LeafV2".equals(j3.get(0).getCustomOptions()[0].name),
					"same-size same-mtime 2nd-level JSON include edit must invalidate cache, got "
							+ j3.get(0).getCustomOptions()[0].name);

			// 4) Creating previously missing include file must invalidate cache!
			Files.writeString(subDir.resolve("opt_missing.json"), """
					{ "name": "AddedOpt", "item": [ { "name": "X", "op": 920 } ], "def": "X" }
					""");
			List<SkinHeader> j4 = SkinCatalog.discover(cfg, root, SkinType.MUSIC_SELECT);
			check(j4.get(0).getCustomOptions().length == 2
					&& "AddedOpt".equals(j4.get(0).getCustomOptions()[1].name),
					"creating previously missing JSON include must invalidate cache");

			// 5) Relative vs absolute path key isolation preserves exact header.getPath() & CustomFile.path
			Path cwdSkin = Path.of("skin/default/select.json");
			if (Files.isRegularFile(cwdSkin)) {
				SkinHeader relHeader = SkinCatalog.loadCachedHeader(cwdSkin);
				SkinHeader absHeader = SkinCatalog.loadCachedHeader(cwdSkin.toAbsolutePath().normalize());
				check(relHeader != null && absHeader != null, "default select.json loads via rel & abs");
				check(!relHeader.getPath().isAbsolute() && absHeader.getPath().isAbsolute(),
						"relative vs absolute path keys must preserve exact Path form");
			}

			// 6) Wildcard JSON include must bypass caching completely!
			Path wildDir = Files.createDirectories(root.resolve("json_wild"));
			Files.writeString(wildDir.resolve("a.json"),
					"[ { \"name\": \"WildOpt\", \"item\": [ { \"name\": \"W1\", \"op\": 930 } ], \"def\": \"W1\" } ]");
			Path wildSkin = wildDir.resolve("wild.json");
			Files.writeString(wildSkin, """
					{
					  "type": 5,
					  "name": "WildJson",
					  "w": 1280,
					  "h": 720,
					  "property": { "include": "*.json" }
					}
					""");
			SkinCatalog.clearHeaderCache();
			SkinHeader w1 = SkinCatalog.loadCachedHeader(wildSkin);
			SkinHeader w2 = SkinCatalog.loadCachedHeader(wildSkin);
			check(w1 != null && w2 != null, "wildcard JSON skin still loads cleanly");
			check(SkinCatalog.getHeaderCacheHitsForTest() == 0 && SkinCatalog.getHeaderCacheMissesForTest() == 2,
					"wildcard JSON include must never be cached");
		} finally {
			deleteRecursively(root);
		}
	}

	private static void verifyNonDeterministicLuaBypass() throws Exception {
		Path root = Files.createTempDirectory("skincatalog-nondet-");
		try {
			SkinCatalog.clearHeaderCache();
			Path luaSkin = root.resolve("rand.luaskin");
			Files.writeString(luaSkin, """
					local r = math.random(1, 100000)
					return { type = 0, name = 'Rand_' .. r, w = 1280, h = 720 }
					""");
			SkinHeader h1 = SkinCatalog.loadCachedHeader(luaSkin);
			SkinHeader h2 = SkinCatalog.loadCachedHeader(luaSkin);
			check(h1 != null && h2 != null, "math.random lua skin still loads");
			check(SkinCatalog.getHeaderCacheHitsForTest() == 0 && SkinCatalog.getHeaderCacheMissesForTest() == 2,
					"math.random lua skin must bypass cache completely");
		} finally {
			deleteRecursively(root);
		}
	}

	private static void verifyMutableHeaderDeepCopyIsolation() throws Exception {
		Path root = Files.createTempDirectory("skincatalog-isolation-");
		try {
			SkinCatalog.clearHeaderCache();
			Config cfg = new Config();
			Path skinPath = root.resolve("iso.luaskin");
			Files.writeString(skinPath, """
					return {
					  type = 0,
					  name = 'OrigName',
					  author = 'OrigAuthor',
					  w = 1920,
					  h = 1080,
					  property = {
					    { name = 'Judge', item = { { name = 'Off', op = 900 }, { name = 'On', op = 901 } }, def = 'Off', category = 'Main' }
					  },
					  filepath = {
					    { name = 'BG', path = 'bg/*.png', def = 'def.png', category = 'Main' }
					  },
					  offset = {
					    { name = 'JudgePos', id = 41, x = true, y = true, category = 'Main' }
					  },
					  category = {
					    { name = 'Main', item = { 'Main' } }
					  }
					}
					""");

			SkinHeader h1 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS).get(0);
			// Mutate EVERY mutable aspect of h1!
			h1.setName("MUTATED_NAME");
			h1.setAuthor("MUTATED_AUTHOR");
			h1.setSkinType(SkinType.PLAY_5KEYS);
			SkinConfig.Property prop = new SkinConfig.Property();
			SkinConfig.Option optVal = new SkinConfig.Option();
			optVal.name = "Judge";
			optVal.value = 901;
			prop.setOption(new SkinConfig.Option[] { optVal });
			SkinConfig.FilePath fileVal = new SkinConfig.FilePath();
			fileVal.name = "BG";
			fileVal.path = "custom.png";
			prop.setFile(new SkinConfig.FilePath[] { fileVal });
			SkinConfig.Offset offVal = new SkinConfig.Offset();
			offVal.name = "JudgePos";
			offVal.x = 77;
			offVal.y = -33;
			prop.setOffset(new SkinConfig.Offset[] { offVal });
			h1.setSkinConfigProperty(prop);
			h1.getCustomOptions()[0].contents[0] = "HACKED";
			h1.getCustomOptions()[0].option[0] = -999;
			h1.getCustomOptions()[0] = null;
			h1.getCustomFiles()[0] = null;
			h1.getCustomOffsets()[0] = null;
			h1.getCustomCategories()[0] = null;

			// Second discover must hit cache AND return completely clean, uncontaminated deep copy!
			long hitsBefore = SkinCatalog.getHeaderCacheHitsForTest();
			SkinHeader h2 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS).get(0);
			check(SkinCatalog.getHeaderCacheHitsForTest() == hitsBefore + 1, "isolation check must be cache hit");
			check(h2 != h1, "must return distinct SkinHeader instance");
			check("OrigName".equals(h2.getName()), "name isolated: " + h2.getName());
			check("OrigAuthor".equals(h2.getAuthor()), "author isolated");
			check(h2.getSkinType() == SkinType.PLAY_7KEYS, "skinType isolated");
			check(h2.getCustomOptions().length == 1 && h2.getCustomOptions()[0] != null, "options array isolated");
			check("Off".equals(h2.getCustomOptions()[0].contents[0]) && h2.getCustomOptions()[0].option[0] == 900,
					"CustomOption inner arrays isolated");
			check(h2.getCustomOptions()[0].getSelectedOption() == SkinProperty.OPTION_RANDOM_VALUE,
					"CustomOption selectedIndex isolated");
			check(h2.getCustomFiles().length == 1 && h2.getCustomFiles()[0].getSelectedFilename() == null,
					"CustomFile selected filename isolated");
			check(h2.getCustomOffsets().length == 5 && h2.getCustomOffsets()[0].getOffset() == null,
					"CustomOffset offset state isolated");

			// Verify CustomCategory item reference identity within h2 (and distinct from h3)!
			SkinHeader h3 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS).get(0);
			check(h2.getCustomCategories().length == 1 && h2.getCustomCategories()[0] != null, "categories isolated");
			check(h2.getCustomCategories()[0].items.length >= 1, "category items present");
			// Verify SkinHeader.copy() preserves CustomNumber + SkinConfig.Offset deep copy when already populated!
			SkinHeader.CustomNumber num = new SkinHeader.CustomNumber("Num", 0, 100, 10);
			h2.setCustomNumbers(new SkinHeader.CustomNumber[] { num });
			h2.setCustomCategories(new SkinHeader.CustomCategory[] {
					new SkinHeader.CustomCategory("All", new SkinHeader.CustomItem[] {
							h2.getCustomOptions()[0], h2.getCustomFiles()[0], h2.getCustomOffsets()[0], num
					})
			});
			h2.setSkinConfigProperty(prop);
			SkinHeader deep = h2.copy();
			check(deep.getCustomCategories()[0].items[0] == deep.getCustomOptions()[0], "category->option identity preserved");
			check(deep.getCustomCategories()[0].items[1] == deep.getCustomFiles()[0], "category->file identity preserved");
			check(deep.getCustomCategories()[0].items[2] == deep.getCustomOffsets()[0], "category->offset identity preserved");
			check(deep.getCustomCategories()[0].items[3] == deep.getCustomNumbers()[0], "category->number identity preserved");
			check(deep.getCustomOffsets()[0].getOffset() != h2.getCustomOffsets()[0].getOffset(), "SkinConfig.Offset cloned");
			deep.getCustomOffsets()[0].getOffset().x = 999;
			check(h2.getCustomOffsets()[0].getOffset().x == 77, "mutating cloned Offset does not affect source");
			check(h3.getCustomOptions()[0] != h2.getCustomOptions()[0], "h3 and h2 do not share CustomOption");
		} finally {
			deleteRecursively(root);
		}
	}

	private static void verifyLr2SkinNeverCachedAndAliasesPreserved() throws Exception {
		Path root = Files.createTempDirectory("skincatalog-lr2-");
		try {
			SkinCatalog.clearHeaderCache();
			Config cfg = new Config();
			Path lr2 = root.resolve("play7.lr2skin");
			Files.writeString(lr2, "#INFORMATION,0,LR2_V1,Tester\n#RESOLUTION,1\n");
			FileTime t0 = Files.getLastModifiedTime(lr2);

			List<SkinHeader> l7 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			List<SkinHeader> l5 = SkinCatalog.discover(cfg, root, SkinType.PLAY_5KEYS);
			check(l7.size() == 1 && "LR2_V1".equals(l7.get(0).getName()), "LR2 7K discovered");
			check(l5.size() == 1 && "LR2_V1".equals(l5.get(0).getName()), "LR2 5K alias preserved");
			check(SkinCatalog.getHeaderCacheSizeForTest() == 0, ".lr2skin must never enter SkinCatalog header cache");

			// Same-size, same-mtime edit on .lr2skin reflects immediately
			Files.writeString(lr2, "#INFORMATION,0,LR2_V2,Tester\n#RESOLUTION,1\n");
			Files.setLastModifiedTime(lr2, t0);
			List<SkinHeader> l7b = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			check(l7b.size() == 1 && "LR2_V2".equals(l7b.get(0).getName()), ".lr2skin edit reflected live");
		} finally {
			deleteRecursively(root);
		}
	}

	private static void verifyBrokenRecoveryRelativeKeyIsolationAndKillSwitch() throws Exception {
		Path root = Files.createTempDirectory("skincatalog-edge-");
		try {
			SkinCatalog.clearHeaderCache();
			Config cfg = new Config();
			Path broken = root.resolve("broken.json");
			Files.writeString(broken, "{ invalid json !!!");
			check(SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS).isEmpty(), "broken json skipped");
			check(SkinCatalog.getHeaderCacheSizeForTest() == 0, "broken json must never be cached");

			// Fix broken json -> discovered & cached
			Files.writeString(broken, "{ \"type\": 0, \"name\": \"Recovered\", \"w\": 1280, \"h\": 720 }");
			List<SkinHeader> ok1 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			check(ok1.size() == 1 && "Recovered".equals(ok1.get(0).getName()), "fixed json recovered");
			check(SkinCatalog.getHeaderCacheSizeForTest() == 1, "valid json cached");

			// Break it again -> evicted cleanly, not served stale!
			Files.writeString(broken, "{ broken again");
			check(SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS).isEmpty(), "re-broken json must not serve stale cache");
			check(SkinCatalog.getHeaderCacheSizeForTest() == 0, "stale broken entry evicted");

			// Restore again -> recovered!
			Files.writeString(broken, "{ \"type\": 0, \"name\": \"Restored\", \"w\": 1280, \"h\": 720 }");
			List<SkinHeader> ok2 = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
			check(ok2.size() == 1 && "Restored".equals(ok2.get(0).getName()), "restored json recovered");

			// Kill-switch property disables cache completely
			String prev = System.getProperty(SkinCatalog.HEADER_CACHE_PROPERTY);
			try {
				System.setProperty(SkinCatalog.HEADER_CACHE_PROPERTY, "false");
				long hitsBefore = SkinCatalog.getHeaderCacheHitsForTest();
				List<SkinHeader> uncached = SkinCatalog.discover(cfg, root, SkinType.PLAY_7KEYS);
				check(uncached.size() == 1 && "Restored".equals(uncached.get(0).getName()), "kill-switch still loads");
				check(SkinCatalog.getHeaderCacheHitsForTest() == hitsBefore, "kill-switch bypasses cache");
			} finally {
				if (prev == null) System.clearProperty(SkinCatalog.HEADER_CACHE_PROPERTY);
				else System.setProperty(SkinCatalog.HEADER_CACHE_PROPERTY, prev);
			}
		} finally {
			deleteRecursively(root);
		}
	}

	private static void verifyMidScanConcurrentSaveNeverStaleCaches() throws Exception {
		Path root = Files.createTempDirectory("skincatalog-toctou-");
		try {
			SkinCatalog.clearHeaderCache();
			Path dep = root.resolve("caption.txt");
			Path lua = root.resolve("mid_save.luaskin");
			Files.writeString(dep, "Blue");
			Files.writeString(lua,
					"local f=assert(io.open('caption.txt','r'));local s=f:read('*l');f:close();"
							+ "print('mid-scan-editor-save');return {type=0,name=s,w=1280,h=720}");
			FileTime origTime = Files.getLastModifiedTime(dep);
			boolean[] saved = { false };
			java.io.PrintStream prevOut = System.out;
			System.setOut(new java.io.PrintStream(new java.io.OutputStream() {
				private final StringBuilder line = new StringBuilder();

				@Override
				public void write(int b) {
					if (b != '\n') {
						line.append((char) b);
						return;
					}
					if (!saved[0] && line.toString().contains("mid-scan-editor-save")) {
						try {
							Files.writeString(dep, "Gold");
							Files.setLastModifiedTime(dep, origTime);
							saved[0] = true;
						} catch (java.io.IOException e) {
							throw new java.io.UncheckedIOException(e);
						}
					}
					line.setLength(0);
				}
			}, true));
			SkinHeader first;
			try {
				first = SkinCatalog.loadCachedHeader(lua);
			} finally {
				System.setOut(prevOut);
			}
			check(saved[0], "mid-scan editor save hook must fire during Lua parse");
			check(first != null && "Blue".equals(first.getName()), "in-flight first scan returns parsed Blue");
			check(SkinCatalog.getHeaderCacheSizeForTest() == 0,
					"mid-scan changed dependency must prevent caching stale Blue");
			SkinHeader second = SkinCatalog.loadCachedHeader(lua);
			SkinHeader third = SkinCatalog.loadCachedHeader(lua);
			check(second != null && "Gold".equals(second.getName()),
					"next scan after mid-scan save must observe Gold, got " + (second != null ? second.getName() : null));
			check(third != null && "Gold".equals(third.getName()),
					"repeat scan must hit cached Gold, got " + (third != null ? third.getName() : null));
			check(SkinCatalog.getHeaderCacheHitsForTest() >= 1, "subsequent unchanged Gold scan hits cache");

			// Also verify JSON root & JSON include mid-scan concurrent saves (same size + same mtime) never stale-cache!
			for (String target : new String[] { "root", "include" }) {
				SkinCatalog.clearHeaderCache();
				Path jDir = Files.createDirectories(root.resolve("json_mid_" + target));
				Path json = Files.writeString(jDir.resolve("a.json"),
						"{\"type\":0,\"name\":\"Rose\",\"property\":{\"include\":\"sub.inc\"},\"filepath\":[{\"name\":\"tex\",\"path\":\"x.png\"}]}");
				Path inc = Files.writeString(jDir.resolve("sub.inc"),
						"[{\"name\":\"Style\",\"item\":[{\"name\":\"Blue\",\"op\":905}]}]");
				boolean[] jsonSaved = { false };
				Path observed = (Path) java.lang.reflect.Proxy.newProxyInstance(
						SkinCatalogHeaderCacheTest.class.getClassLoader(),
						new Class<?>[] { Path.class },
						(proxy, method, args) -> {
							if (!jsonSaved[0] && "getParent".equals(method.getName())
									&& StackWalker.getInstance().walk(s -> s.anyMatch(f -> "loadJsonSkinHeader".equals(f.getMethodName())))) {
								Path mod = "root".equals(target) ? json : inc;
								FileTime mt = Files.getLastModifiedTime(mod);
								String content = Files.readString(mod);
								Files.writeString(mod, "root".equals(target)
										? content.replace("Rose", "Lily")
										: content.replace("Blue", "Gold"));
								Files.setLastModifiedTime(mod, mt);
								jsonSaved[0] = true;
							}
							return method.invoke(json, args);
						});
				SkinHeader jFirst = SkinCatalog.loadCachedHeader(observed);
				check(jsonSaved[0], "JSON mid-scan save must fire for " + target);
				check(jFirst != null && ("Rose/Blue").equals(jFirst.getName() + "/" + jFirst.getCustomOptions()[0].contents[0]),
						"JSON first scan reflects parsed pre-save snapshot for " + target);
				check(SkinCatalog.getHeaderCacheSizeForTest() == 0,
						"JSON mid-scan save must discard stale cache entry for " + target);
				SkinHeader jSecond = SkinCatalog.loadCachedHeader(json);
				SkinHeader jThird = SkinCatalog.loadCachedHeader(json);
				String expected = "root".equals(target) ? "Lily/Blue" : "Rose/Gold";
				check(jSecond != null && expected.equals(jSecond.getName() + "/" + jSecond.getCustomOptions()[0].contents[0]),
						"JSON nextScan must see updated " + expected + " for " + target);
				check(jThird != null && expected.equals(jThird.getName() + "/" + jThird.getCustomOptions()[0].contents[0]),
						"JSON repeat scan must hit updated " + expected + " for " + target);
			}
		} finally {
			deleteRecursively(root);
		}
	}

	private static void verifyTemporaryFileLockNeverStaleCaches() throws Exception {
		java.nio.file.OpenOption noShareRead = resolveNoShareReadOption();
		if (noShareRead == null) {
			return;
		}
		Path root = Files.createTempDirectory("skincatalog-lock-");
		try {
			// 1) Lua io.open hitting Windows NOSHARE_READ temporary lock must NOT cache degraded fallback!
			SkinCatalog.clearHeaderCache();
			Path luaPart = Files.writeString(root.resolve("part.txt"), "Found");
			Path luaSkin = Files.writeString(root.resolve("lock_lua.luaskin"),
					"local f=io.open('part.txt','r'); local s=f and f:read('*l') or 'NoFile'; "
							+ "if f then f:close() end; return {type=0, name=s, w=1280, h=720}");
			try (var ch = java.nio.channels.FileChannel.open(
					luaPart, java.nio.file.StandardOpenOption.READ, java.nio.file.StandardOpenOption.WRITE, noShareRead)) {
				SkinHeader locked = SkinCatalog.loadCachedHeader(luaSkin);
				check(locked != null && "NoFile".equals(locked.getName()), "locked Lua dependency degrades to NoFile");
			}
			check(SkinCatalog.getHeaderCacheSizeForTest() == 0,
					"temporarily locked Lua io.open must mark header non-cacheable");
			SkinHeader unlockedLua1 = SkinCatalog.loadCachedHeader(luaSkin);
			SkinHeader unlockedLua2 = SkinCatalog.loadCachedHeader(luaSkin);
			check(unlockedLua1 != null && "Found".equals(unlockedLua1.getName()),
					"unlocked Lua scan must recover Found, got " + (unlockedLua1 != null ? unlockedLua1.getName() : null));
			check(unlockedLua2 != null && "Found".equals(unlockedLua2.getName()), "repeat unlocked Lua scan hits Found");

			// 2) JSON include hitting Windows NOSHARE_READ temporary lock must NOT cache missing-option header!
			SkinCatalog.clearHeaderCache();
			Path jsonPart = Files.writeString(root.resolve("part.inc"),
					"[{\"name\":\"LockedOpt\",\"item\":[{\"name\":\"V1\",\"op\":905}]}]");
			Path jsonSkin = Files.writeString(root.resolve("lock_json.json"),
					"{\"type\":0,\"name\":\"JsonLock\",\"property\":{\"include\":\"part.inc\"}}");
			try (var ch = java.nio.channels.FileChannel.open(
					jsonPart, java.nio.file.StandardOpenOption.READ, java.nio.file.StandardOpenOption.WRITE, noShareRead)) {
				SkinHeader locked = SkinCatalog.loadCachedHeader(jsonSkin);
				check(locked != null && locked.getCustomOptions().length == 0,
						"locked JSON include degrades cleanly to 0 options");
			}
			check(SkinCatalog.getHeaderCacheSizeForTest() == 0,
					"temporarily locked JSON include must mark header non-cacheable");
			SkinHeader unlockedJson1 = SkinCatalog.loadCachedHeader(jsonSkin);
			SkinHeader unlockedJson2 = SkinCatalog.loadCachedHeader(jsonSkin);
			check(unlockedJson1 != null && unlockedJson1.getCustomOptions().length == 1,
					"unlocked JSON scan must recover included option");
			check(unlockedJson2 != null && unlockedJson2.getCustomOptions().length == 1,
					"repeat unlocked JSON scan hits cached full header");
		} finally {
			deleteRecursively(root);
		}
	}

	private static java.nio.file.OpenOption resolveNoShareReadOption() {
		if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
			return null;
		}
		try {
			Class<?> cls = Class.forName("com.sun.nio.file.ExtendedOpenOption");
			@SuppressWarnings("unchecked")
			Enum<?> opt = Enum.valueOf((Class<Enum>) cls, "NOSHARE_READ");
			return (java.nio.file.OpenOption) opt;
		} catch (Throwable t) {
			return null;
		}
	}

	private static void deleteRecursively(Path dir) throws Exception {
		if (!Files.exists(dir)) return;
		try (var stream = Files.walk(dir)) {
			for (Path p : stream.sorted((a, b) -> b.compareTo(a)).toList()) {
				Files.deleteIfExists(p);
			}
		}
	}

	private static void check(boolean ok, String msg) {
		if (!ok) {
			throw new AssertionError(msg);
		}
		checks++;
	}
}
