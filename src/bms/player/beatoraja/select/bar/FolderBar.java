package bms.player.beatoraja.select.bar;

import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.song.*;
import bms.player.beatoraja.song.archive.SongArchives;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * ファイルシステムと連動したフォルダバー。
 *
 * @author exch
 */
public class FolderBar extends DirectoryBar {

    private final FolderData folder;
    private final String crc;

    public FolderBar(MusicSelector selector, FolderData folder, String crc) {
        super(selector);
        this.folder = folder;
        this.crc = crc;
    }

    public final FolderData getFolderData() {
        return folder;
    }

    public final String getCRC() {
        return crc;
    }

    @Override
    public final String getTitle() {
        return folder.getTitle();
    }

    @Override
    public Bar[] getChildren() {
        final SongDatabaseAccessor songdb = selector.getSongDatabase();
        final SongData[] parentSongs = songdb.getSongDatas("parent", crc);
        final String rootpath = Paths.get(".").toAbsolutePath().toString();
        final boolean packFolder = isMultiSongPackFolder(folder);

        if (packFolder) {
            final SongData[] directSongs = songdb.getSongDatas("folder", crc);
            final FolderData[] childFolders = songdb.getFolderDatas("parent", crc);
            if (directSongs.length > 0) {
                List<Bar> combined = new ArrayList<>(childFolders.length + directSongs.length);
                for (FolderData child : childFolders) {
                    combined.add(toChildFolderBar(child, rootpath));
                }
                combined.addAll(Arrays.asList(SongBar.toSongBarArray(directSongs)));
                return combined.toArray(Bar[]::new);
            }
            if (parentSongs.length > 0) {
                List<Bar> combined = new ArrayList<>(childFolders.length + parentSongs.length);
                for (FolderData child : childFolders) {
                    String ccrc = childCrc(child, rootpath);
                    if (songdb.getFolderDatas("parent", ccrc).length > 0) {
                        combined.add(new FolderBar(selector, child, ccrc));
                    }
                }
                combined.addAll(Arrays.asList(SongBar.toSongBarArray(parentSongs)));
                return combined.toArray(Bar[]::new);
            }
            return Stream.of(childFolders).map(child -> toChildFolderBar(child, rootpath)).toArray(Bar[]::new);
        }

        if (parentSongs.length > 0) {
            // Loose directory may contain both direct loose song subfolders and sibling .bmsz packs
            // (including .bmsz packs with only nested subdirs and no root chart). Expose any child .bmsz
            // pack that has nested subfolders or child songs alongside parentSongs, while leaving ordinary
            // loose/zip/rar directories and flat root-only .bmsz packs 100% unchanged.
            FolderData[] childFolders = songdb.getFolderDatas("parent", crc);
            List<FolderBar> nestedPacks = null;
            for (FolderData child : childFolders) {
                if (isMultiSongPackFolder(child)) {
                    String ccrc = childCrc(child, rootpath);
                    if (songdb.getFolderDatas("parent", ccrc).length > 0
                            || songdb.getSongDatas("parent", ccrc).length > 0) {
                        if (nestedPacks == null) {
                            nestedPacks = new ArrayList<>();
                        }
                        nestedPacks.add(new FolderBar(selector, child, ccrc));
                    }
                }
            }
            if (nestedPacks == null) {
                return SongBar.toSongBarArray(parentSongs);
            }
            SongBar[] songBars = SongBar.toSongBarArray(parentSongs);
            Bar[] combined = new Bar[nestedPacks.size() + songBars.length];
            int idx = 0;
            for (FolderBar packBar : nestedPacks) {
                combined[idx++] = packBar;
            }
            System.arraycopy(songBars, 0, combined, idx, songBars.length);
            return combined;
        }

        return Stream.of(songdb.getFolderDatas("parent", crc))
                .map(child -> toChildFolderBar(child, rootpath))
                .toArray(Bar[]::new);
    }

    public String getStatusCrc() {
        String path = stripTrailingSeparator(folder.getPath());
        return SongUtils.crc32(path, new String[0], new File(".").getAbsolutePath());
    }

    public boolean isMultiSongPack() {
        return isMultiSongPackFolder(folder);
    }

    public String getNodeKey() {
        return "folder:" + getStatusCrc() + (isMultiSongPack() ? ":pack" : "");
    }

    public void updateFolderStatus() {
        bms.player.beatoraja.select.FolderLampIndex index = selector != null ? selector.getFolderLampIndex() : null;
        if (index != null) {
            index.updateSingleFolderBar(selector, this);
            return;
        }
        SongDatabaseAccessor songdb = selector.getSongDatabase();
        final String ccrc = getStatusCrc();
        SongData[] parentSongs = songdb.getSongDatas("parent", ccrc);
        if (isMultiSongPackFolder(folder)) {
            SongData[] directSongs = songdb.getSongDatas("folder", ccrc);
            if (directSongs.length > 0) {
                SongData[] merged = Arrays.copyOf(parentSongs, parentSongs.length + directSongs.length);
                System.arraycopy(directSongs, 0, merged, parentSongs.length, directSongs.length);
                updateFolderStatus(merged);
                return;
            }
        }
        updateFolderStatus(parentSongs);
    }

    private FolderBar toChildFolderBar(FolderData child, String rootpath) {
        return new FolderBar(selector, child, childCrc(child, rootpath));
    }

    private static String childCrc(FolderData child, String rootpath) {
        return SongUtils.crc32(stripTrailingSeparator(child.getPath()), new String[0], rootpath);
    }

    private static String stripTrailingSeparator(String path) {
        if (path != null && path.endsWith(String.valueOf(File.separatorChar))) {
            return path.substring(0, path.length() - 1);
        }
        return path;
    }

    private static boolean isMultiSongPackFolder(FolderData folder) {
        return folder != null && isMultiSongPackPath(stripTrailingSeparator(folder.getPath()));
    }

    private static boolean isMultiSongPackPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty() || rawPath.indexOf('!') < 0) {
            return false;
        }
        try {
            Path archive = SongArchives.archivePath(Path.of(rawPath));
            return archive != null && SongArchives.isMultiSongPack(archive);
        } catch (RuntimeException e) {
            return false;
        }
    }
}
