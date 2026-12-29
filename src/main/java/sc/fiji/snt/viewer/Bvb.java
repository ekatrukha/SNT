/*-
 * #%L
 * Fiji distribution of ImageJ for the life sciences.
 * %%
 * Copyright (C) 2010 - 2026 Fiji developers.
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-3.0.html>.
 * #L%
 */

package sc.fiji.snt.viewer;

import java.awt.Color;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;

import bvb.core.BVBCards;
import bvb.core.BVBHost;
import bvb.core.BigVolumeBrowser;
import bvb.gui.data.BVBSpimDataInfo;
import bvb.scene.VisSpots;
import bvb.shapes.BasicShape;
import bvb.shapes.SkeletonData;
import bvb.shapes.SkeletonShape;
import bvb.shapes.Spots;
import net.imglib2.RealPoint;
import bdv.viewer.SourceAndConverter;
import bvvpg.vistools.BvvStackSource;
import mpicbg.spim.data.generic.AbstractSpimData;
import net.imglib2.util.ValuePair;
import ij.ImagePlus;
import sc.fiji.snt.BookmarkManager;
import sc.fiji.snt.Path;
import sc.fiji.snt.SNT;
import sc.fiji.snt.SNTPrefs;
import sc.fiji.snt.SNTUtils;
import sc.fiji.snt.Tree;
import sc.fiji.snt.gui.IconFactory;
import sc.fiji.snt.util.SNTPoint;

/**
 * Shows SNT's image and reconstructions in BigVolumeBrowser (BVB) and keeps them up to date with the Path Manager.
 * Each {@link Tree} becomes one BVB skeleton (one per frame for time-lapse data), drawn as tubes or centre lines with
 * BVB's own render settings; bookmarks and annotations become spot layers.
 * <p>
 * Paths can also be traced, branched, extended and selected by clicking in BVB ({@link BvbTracer}, from the "SNT"
 * card, with SNT's keys and a right-click menu, {@link BvbMenu}). Opened from the 3D tab, this class shows SNT's
 * image or the sources of its stream viewer; as SNT's stream viewer itself, it is wrapped by
 * {@link BvbStreamViewer}.
 * </p>
 * <p>
 * BVB is an optional dependency: check {@link sc.fiji.snt.util.Integration#BVB} before using this class.
 * </p>
 */
public class Bvb {

	static { net.imagej.patcher.LegacyInjector.preinit(); } // required for _every_ class that imports ij. classes

	/** Title of the BVB window. */
	public static final String TITLE = "SNT BigVolumeBrowser";

	private final SNT snt;
	private volatile BigVolumeBrowser bvb;
	private final Host host = new Host();

	/** Skeletons shown, by key (tree label, plus frame for time-lapse data). */
	private final Map<String, Rendered> rendered = new LinkedHashMap<>();
	/** The images shown. Their BVB sources are new after each restart of BVB, see {@link #getImageSources()} */
	private final List<AbstractSpimData<?>> images = new java.util.concurrent.CopyOnWriteArrayList<>();
	/** the settings of SNT's card (without SNT: the defaults, as there is no card) */
	private final BvbSettings settings;
	private BvbSettingsDialog settingsDialog;
	private final AtomicBoolean pathSizesPending = new AtomicBoolean(), pathStylePending = new AtomicBoolean();
	/** tracing by clicks in BVB (SNT's card), created with the first BVB window */
	private BvbTracer tracer;

	BvbTracer tracer() {
		if (tracer == null) tracer = new BvbTracer(snt, this);
		return tracer;
	}
	/** run after BVB restarted (its window is then new), e.g. to tether the new window to SNT */
	private volatile Runnable restartListener;

	/**
	 * Sets what to do after BVB restarts: a restart (e.g. after a change of BVB's render settings) replaces the
	 * window.
	 *
	 * @param listener run after a restart, or null
	 */
	void setRestartListener(final Runnable listener) {
		restartListener = listener;
	}

	/** gamma of the colours and of the opacity a volume starts with: shows dim structures better than 1 */
	private static final double INITIAL_GAMMA = 2;

	/** Trees added with {@link #addTree(Tree)} (not from the Path Manager), by label. */
	private final Map<String, Tree> standaloneTrees = new LinkedHashMap<>();
	/** Spot layers (SNT's bookmarks, script annotations) by name: one {@link Spots} per frame. */
	private final Map<String, List<Spots>> spotLayers = new LinkedHashMap<>();
	/** Name of the spot layer that shows SNT's Bookmark Manager */
	public static final String BOOKMARKS_LAYER = "SNT bookmarks";
	private Runnable bookmarkListener;
	private final java.util.concurrent.atomic.AtomicBoolean bookmarkSyncPending = new java.util.concurrent.atomic.AtomicBoolean();
	private double defaultMarkerRadius = -1;

	/** A shown skeleton and what it was built from, to tell geometry changes from colour-only ones. */
	private static class Rendered {
		final SkeletonShape shape;
		long geometryHash;
		long colorHash;

		Rendered(final SkeletonShape shape, final long geometryHash, final long colorHash) {
			this.shape = shape;
			this.geometryHash = geometryHash;
			this.colorHash = colorHash;
		}
	}

	/**
	 * Creates a viewer tethered to SNT: {@link #syncPathManagerList()} shows SNT's paths.
	 *
	 * @param snt the SNT instance
	 */
	public Bvb(final SNT snt) {
		this.snt = snt;
		this.settings = (snt == null) ? new BvbSettings() : BvbSettings.load();
	}

	/** Creates a standalone viewer (e.g., for scripts): add trees with {@link #addTree(Tree)}. */
	public Bvb() {
		this(null);
	}

	/**
	 * Opens the BVB window, if not open yet. Call it from a background thread.
	 *
	 * @return the BVB instance
	 */
	public synchronized BigVolumeBrowser show() {
		if (bvb == null || bvb.isClosed()) {
			rendered.clear();
			images.clear();
			synchronized (spotLayers) {
				spotLayers.clear();
			}
			final BigVolumeBrowser newBvb = new BigVolumeBrowser();
			newBvb.startBVB(TITLE, host);
			bvb = newBvb;
			listenToBookmarks(true);
		}
		return bvb;
	}

	/** @return the BVB instance, or null if the window was never opened or was closed */
	public BigVolumeBrowser getBVB() {
		final BigVolumeBrowser b = bvb;
		return (b == null || b.isClosed()) ? null : b;
	}

	/** @return whether the BVB window is open */
	public boolean isOpen() {
		return getBVB() != null;
	}

	/** Brings the BVB window to the front, if open. */
	public void toFront() {
		final BigVolumeBrowser b = getBVB();
		if (b != null) SwingUtilities.invokeLater(() -> b.bvvFrame.toFront());
	}

	/**
	 * Syncs everything shown from SNT: the paths of the Path Manager and the bookmarks.
	 */
	public void sync() {
		if (snt == null)
			throw new IllegalArgumentException("Only available in SNT-tethered instances");
		syncPathManagerList();
		syncBookmarks();
	}

	/** @return the SNT instance this viewer is tethered to, or null */
	public SNT getSNT() {
		return snt;
	}

	/**
	 * Shows SNT's image in BVB (all channels and frames of the image being traced). Nothing happens in Stream mode
	 * or if SNT has no image.
	 *
	 * @return true if an image was added
	 */
	public boolean showSNTImage() {
		if (snt == null) return false;
		if (snt.isStreamMode()) return showStreamedData();
		final ImagePlus imp = snt.getImagePlus();
		if (imp == null) {
			SNTUtils.log("BVB: no image to show (no image loaded)");
			return false;
		}
		return showImage(imp);
	}

	/**
	 * Stream mode: shows the sources of SNT's big viewer (BVV or BDV) in BVB, with their colors and display ranges.
	 * The sources themselves are shared, so their data is not loaded twice. Links BVB's timepoint with that viewer's.
	 *
	 * @return true if sources were added
	 */
	public boolean showStreamedData() {
		final AbstractBigViewer viewer = (snt == null || snt.getUI() == null) ? null : snt.getUI().getActiveBigViewer();
		final bdv.viewer.SynchronizedViewerState state = (viewer == null || viewer.isDisposed()) ? null : viewer.getViewerState();
		if (state == null) {
			SNTUtils.log("BVB: no streamed data to show (no BVV/BDV viewer open)");
			return false;
		}
		// BVB is SNT's stream viewer itself (BvbStreamViewer): its data is already here
		if (viewer instanceof BvbStreamViewer sv && sv.getBvb() == this) return !images.isEmpty();
		final List<SourceAndConverter<?>> sacs = new ArrayList<>(state.getSources());
		if (sacs.isEmpty()) return false;
		final String path = viewer.getPrimarySourcePath();
		final String name = (path == null || path.isBlank()) ? "SNT Stream data" : SNTUtils.getLastElement(path);
		final boolean any = !showSources(sacs, name).isEmpty();
		if (any) linkStreamViewer(viewer);
		return any;
	}

	/**
	 * Shows sources in BVB, sharing their data with whoever made them (nothing is loaded twice). Their colors and
	 * display ranges are kept when their converters have them.
	 *
	 * @param sacs the sources, with their converters
	 * @param name the name of their group in BVB's data panel
	 * @return the BVB sources added (one per source shown)
	 */
	public List<BvvStackSource<?>> showSources(final List<? extends SourceAndConverter<?>> sacs, final String name) {
		final List<bdv.viewer.Source<?>> srcs = new ArrayList<>(sacs.size());
		final List<Object> converters = new ArrayList<>(sacs.size());
		for (final SourceAndConverter<?> sac : sacs) {
			srcs.add(sac.getSpimSource());
			converters.add(sac.getConverter());
		}
		return addSources(srcs, converters, name);
	}

	/**
	 * Shows sources in BVB, sharing their data (nothing is copied), e.g. the channels of an image wrapped as
	 * sources with its calibration.
	 *
	 * @param srcs the sources
	 * @param name the name of their group in BVB's data panel
	 * @return the BVB sources added (one per source shown)
	 */
	public List<BvvStackSource<?>> showSourceList(final List<? extends bdv.viewer.Source<?>> srcs, final String name) {
		return addSources(new ArrayList<>(srcs), java.util.Collections.nCopies(srcs.size(), null), name);
	}

	/**
	 * Shows a dataset (BDV XML/HDF5, IMS, ...) in BVB with its own loader, so its data is cached once.
	 *
	 * @param spimData the dataset
	 * @param name     the name of its group in BVB's data panel
	 * @return the BVB sources added (one per setup)
	 */
	public List<BvvStackSource<?>> showSpimData(final AbstractSpimData<?> spimData, final String name) {
		final BigVolumeBrowser b = show();
		final ValuePair<AbstractSpimData<?>, List<BvvStackSource<?>>> added = onEDT(
				() -> b.addSpimData(spimData, new BVBSpimDataInfo(name, b.dataTreeModel.getIconZarr())));
		if (added == null) return List.of();
		imageAdded(added);
		return added.getB();
	}

	/** Adds sources, one group per pixel type (BVB adds a list of sources of one type at a time). */
	private List<BvvStackSource<?>> addSources(final List<bdv.viewer.Source<?>> srcs, final List<Object> converters,
			final String name) {
		final BigVolumeBrowser b = show();
		final Map<Class<?>, List<Integer>> byType = new LinkedHashMap<>();
		for (int i = 0; i < srcs.size(); i++)
			byType.computeIfAbsent(srcs.get(i).getType().getClass(), k -> new ArrayList<>()).add(i);
		final List<BvvStackSource<?>> shown = new ArrayList<>();
		for (final List<Integer> group : byType.values()) {
			final List<bdv.viewer.Source<?>> part = new ArrayList<>();
			final List<String> names = new ArrayList<>();
			for (final int i : group) {
				part.add(srcs.get(i));
				names.add(srcs.get(i).getName());
			}
			final ValuePair<AbstractSpimData<?>, List<BvvStackSource<?>>> added;
			try {
				added = onEDT(() -> b.addSourcesList(part, name, names, b.dataTreeModel.getIconZarr()));
			} catch (final RuntimeException ex) {
				SNTUtils.log("BVB: could not show " + names + ": " + ex.getMessage());
				continue;
			}
			if (added == null) continue;
			imageAdded(added);
			shown.addAll(added.getB());
			for (int k = 0; k < group.size() && k < added.getB().size(); k++)
				applyConverter(converters.get(group.get(k)), added.getB().get(k));
		}
		return shown;
	}

	/** Keeps track of an image added to BVB, and gives its volumes the look they start with. */
	private void imageAdded(final ValuePair<AbstractSpimData<?>, List<BvvStackSource<?>>> added) {
		images.add(added.getA());
		for (final BvvStackSource<?> source : added.getB()) {
			source.setDisplayGamma(INITIAL_GAMMA);
			source.setAlphaGamma(INITIAL_GAMMA);
		}
	}

	/** Gives a BVB source the color and display range of a converter, if it has them. */
	private static void applyConverter(final Object converter, final BvvStackSource<?> bs) {
		if (!(converter instanceof net.imglib2.display.ColorConverter cc)) return;
		bs.setDisplayRangeBounds(Math.min(0, cc.getMin()), Math.max(cc.getMax(), bs.getConverterSetups().get(0).getDisplayRangeMax()));
		bs.setDisplayRange(cc.getMin(), cc.getMax());
		if (cc.supportsColor()) bs.setColor(cc.getColor());
	}

	/**
	 * Adds an image to BVB. Coordinates follow its calibration, as SNT's paths do.
	 *
	 * @param imp the image
	 * @return true if it was added (BVB logs why it was not)
	 */
	public boolean showImage(final ImagePlus imp) {
		final BigVolumeBrowser b = show();
		final ValuePair<AbstractSpimData<?>, List<BvvStackSource<?>>> added = onEDT(() -> b.addImagePlus(imp));
		if (added != null) {
			imageAdded(added);
			fitFullRangeToData(imp, added.getB());
		}
		// start at the frame shown in SNT's image window; from there on the two are independent (as in SNT's BVV
		// viewer), and SNT traces on the frame BVB shows (see BvbFrameLoader)
		if (added != null && imp.getNFrames() > 1) setBVBTimepoint(imp.getT() - 1);
		return added != null;
	}

	/**
	 * A 16-bit image whose display range is the whole 0-65535 range (as some TIFF files store it) would look black:
	 * its channels then show their data's min-max instead, as SNT's BVV viewer does with its image statistics.
	 */
	private static void fitFullRangeToData(final ImagePlus imp, final List<BvvStackSource<?>> sources) {
		if (imp.getBitDepth() != 16) return;
		final ij.process.LUT[] luts = imp.getLuts();
		for (int c = 0; c < sources.size() && c < imp.getNChannels(); c++) {
			final double min = (luts.length > c) ? luts[c].min : imp.getDisplayRangeMin();
			final double max = (luts.length > c) ? luts[c].max : imp.getDisplayRangeMax();
			if (min > 0 || max < 65535) continue; // a range was chosen: keep it
			final int[] range = dataRange(imp, c + 1);
			if (range[1] > range[0]) sources.get(c).setDisplayRange(range[0], range[1]);
		}
	}

	/** min and max of a channel of a 16-bit image, at the frame shown in its window */
	private static int[] dataRange(final ImagePlus imp, final int channel) {
		int min = 65535, max = 0;
		for (int z = 1; z <= imp.getNSlices(); z++) {
			final short[] px = (short[]) imp.getStack().getPixels(imp.getStackIndex(channel, z, imp.getT()));
			for (final short v : px) {
				final int u = v & 0xffff;
				if (u < min) min = u;
				if (u > max) max = u;
			}
		}
		return new int[] { min, max };
	}

	/**
	 * Opens an image from a path or URI (BDV XML/HDF5, OME-Zarr, N5, or anything Bio-Formats reads) in BVB.
	 *
	 * @param location the file path or URI
	 * @throws java.io.IOException if it cannot be read
	 */
	public void showImage(final String location) throws java.io.IOException {
		imageAdded(show().openData(location));
	}

	/**
	 * @return the BVB sources of the images shown (one per channel), e.g. to read their pixels with
	 *         {@link BigVolumeBrowser#getSourceRAI(BvvStackSource, int, int)}
	 */
	public List<BvvStackSource<?>> getImageSources() {
		final List<BvvStackSource<?>> sources = new ArrayList<>();
		final BigVolumeBrowser b = getBVB();
		if (b == null) return sources;
		for (final AbstractSpimData<?> image : images) {
			final List<BvvStackSource<?>> channels = b.getBVVSourcesList(image);
			if (channels != null) sources.addAll(channels);
		}
		return sources;
	}

	/**
	 * (Re)loads the paths of the Path Manager: new trees are added, changed ones rebuilt (or only recoloured if their
	 * geometry did not change), and deleted ones removed. Any thread.
	 *
	 * @return true if the Path Manager has paths
	 * @throws IllegalArgumentException if this viewer is not tethered to SNT
	 */
	public boolean syncPathManagerList() {
		if (snt == null)
			throw new IllegalArgumentException("Only available in SNT-tethered instances");
		final Collection<Tree> trees = snt.getPathAndFillManager().getTrees();
		final Map<String, Tree> byLabel = new LinkedHashMap<>(standaloneTrees);
		// SNT's display options: a tree isolated in the Path Manager ("Hide others"), "Only selected paths"
		final int isolated = snt.isTreeIsolationActive() ? snt.getIsolatedTreeID() : -1;
		final boolean onlySelected = snt.isOnlySelectedPathsVisible();
		for (final Tree tree : trees) {
			if (isolated != -1 && tree.getTreeID() != isolated) continue;
			if (!onlySelected) {
				byLabel.put(label(tree), tree);
				continue;
			}
			final List<Path> selected = new ArrayList<>();
			for (final Path p : tree.list()) if (p.isSelected()) selected.add(p);
			if (selected.isEmpty()) continue;
			final Tree shown = new Tree(selected);
			shown.setLabel(label(tree));
			byLabel.put(label(tree), shown);
		}
		sync(byLabel);
		// "Only active C/T position" also decides whether bookmarks are shown per frame
		final boolean byFrame = showPerFrame();
		if (lastShowPerFrame != null && lastShowPerFrame != byFrame) syncBookmarks();
		lastShowPerFrame = byFrame;
		return !trees.isEmpty();
	}

	private volatile Boolean lastShowPerFrame;
	private final java.util.concurrent.atomic.AtomicBoolean pathSyncPending = new java.util.concurrent.atomic.AtomicBoolean();

	/**
	 * Syncs the paths of the Path Manager on a background thread, once for a burst of requests (SNT asks after
	 * every change: edits, selection, display options). Does nothing if BVB is not open.
	 */
	public void requestSync() {
		if (snt == null || !isOpen() || !pathSyncPending.compareAndSet(false, true)) return;
		pathSyncsInFlight.incrementAndGet();
		new Thread(() -> {
			try {
				Thread.sleep(50);
				pathSyncPending.set(false);
				if (isOpen()) syncPathManagerList();
			} catch (final InterruptedException e) {
				Thread.currentThread().interrupt();
				pathSyncPending.set(false);
			} finally {
				pathSyncsInFlight.decrementAndGet();
			}
		}, "SNT BVB sync").start();
	}

	/**
	 * Waits until the path syncs requested so far are done, so that BVB shows (and picks) what SNT has, e.g. a path
	 * clicked right after it was finished. Not on the Swing thread.
	 *
	 * @param timeoutMs the longest wait
	 * @return true if no sync is left
	 */
	boolean awaitPathSync(final long timeoutMs) {
		final long end = System.currentTimeMillis() + timeoutMs;
		while (pathSyncsInFlight.get() > 0 && System.currentTimeMillis() < end) {
			try {
				Thread.sleep(10);
			} catch (final InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
		return pathSyncsInFlight.get() == 0;
	}

	private final java.util.concurrent.atomic.AtomicInteger pathSyncsInFlight = new java.util.concurrent.atomic.AtomicInteger();

	/**
	 * Adds a tree (or replaces the one with the same label). Any thread.
	 *
	 * @param tree the tree; its label identifies it
	 */
	public void addTree(final Tree tree) {
		standaloneTrees.put(label(tree), tree);
		if (snt != null) syncPathManagerList();
		else sync(new LinkedHashMap<>(standaloneTrees));
	}

	/**
	 * Removes a tree added with {@link #addTree(Tree)}.
	 *
	 * @param tree the tree
	 * @return true if it was shown
	 */
	public boolean removeTree(final Tree tree) {
		final boolean removed = standaloneTrees.remove(label(tree)) != null;
		if (removed) {
			if (snt != null) syncPathManagerList();
			else sync(new LinkedHashMap<>(standaloneTrees));
		}
		return removed;
	}

	/** @return the BVB skeletons currently shown, by key (tree label, with the frame for time-lapse data) */
	public Map<String, SkeletonShape> getSkeletons() {
		synchronized (rendered) {
			final Map<String, SkeletonShape> out = new LinkedHashMap<>();
			rendered.forEach((k, v) -> out.put(k, v.shape));
			return out;
		}
	}

	/** Closes the BVB window. */
	public void dispose() {
		if (tracer != null) tracer.detach();
		listenToBookmarks(false);
		unlinkStreamViewer();
		final BigVolumeBrowser b = bvb;
		if (b != null && !b.isClosed()) SwingUtilities.invokeLater(b::shutDownAll);
	}

	/**
	 * Shows the bookmarks of SNT's Bookmark Manager as spots (layer {@value #BOOKMARKS_LAYER}).
	 * Called automatically when bookmarks change while BVB is open.
	 *
	 * @return the number of bookmarks shown
	 */
	public int syncBookmarks() {
		final BookmarkManager manager = bookmarkManager();
		if (manager == null) return 0;
		final List<BookmarkManager.Marker> markers = onEDT(manager::getMarkers);
		if (markers == null) return 0;
		final List<SNTPoint> points = new ArrayList<>(markers.size());
		final List<Float> radii = new ArrayList<>(markers.size());
		final List<Color> colors = new ArrayList<>(markers.size());
		final List<Integer> frames = new ArrayList<>(markers.size());
		for (final BookmarkManager.Marker m : markers) {
			points.add(new sc.fiji.snt.util.PointInImage(m.x(), m.y(), m.z()));
			radii.add(m.size()); // 0: default radius
			colors.add(m.color()); // null: default color
			frames.add(m.frame());
		}
		setAnnotations(BOOKMARKS_LAYER, points, radii, colors, frames);
		return markers.size();
	}

	/**
	 * Shows points as spheres, as a named layer that replaces any earlier layer of that name.
	 *
	 * @param layer  the layer's name (its group in BVB's data panel)
	 * @param points the centres, in world (calibrated) coordinates
	 * @param radius the sphere radius in world units, or 0 for {@link #getDefaultMarkerRadius()}
	 * @param color  the color, or null for yellow
	 */
	public void setAnnotations(final String layer, final Collection<? extends SNTPoint> points, final float radius,
			final Color color) {
		final int n = points.size();
		setAnnotations(layer, new ArrayList<>(points), java.util.Collections.nCopies(n, radius),
				java.util.Collections.nCopies(n, color), null);
	}

	/**
	 * Shows points as spheres, as a named layer that replaces any earlier layer of that name. With time-lapse data
	 * and SNT's "Only active C/T position" option on, each point is shown only at its frame; otherwise at all
	 * timepoints.
	 *
	 * @param layer  the layer's name (its group in BVB's data panel)
	 * @param points the centres, in world (calibrated) coordinates
	 * @param radii  one radius per point, in world units (0: {@link #getDefaultMarkerRadius()}), or null for
	 *               the default radius
	 * @param colors one color per point (null entries: yellow), or null for yellow
	 * @param frames one frame per point (1-based), or null to show the points at all timepoints
	 */
	public synchronized void setAnnotations(final String layer, final List<? extends SNTPoint> points,
			final List<Float> radii, final List<Color> colors, final List<Integer> frames) {
		final BigVolumeBrowser b = show();
		final boolean timeLapse = frames != null && showPerFrame();
		final Map<Integer, List<Integer>> byFrame = new TreeMap<>(); // frame (or -1) -> point indices
		for (int i = 0; i < points.size(); i++) {
			if (points.get(i) == null) continue;
			final int frame = timeLapse ? Math.max(1, frames.get(i)) : -1;
			byFrame.computeIfAbsent(frame, k -> new ArrayList<>()).add(i);
		}
		final double defRadius = getDefaultMarkerRadius();
		final List<Spots> shapes = new ArrayList<>();
		byFrame.forEach((frame, idx) -> {
			final List<RealPoint> centres = new ArrayList<>(idx.size());
			final float[] diameters = new float[idx.size()];
			final float[] rgba = new float[idx.size() * 4];
			for (int k = 0; k < idx.size(); k++) {
				final int i = idx.get(k);
				final SNTPoint p = points.get(i);
				centres.add(new RealPoint(p.getX(), p.getY(), p.getZ()));
				final float r = (radii == null || radii.get(i) == null || radii.get(i) <= 0) ? (float) defRadius : radii.get(i);
				diameters[k] = 2 * r;
				final Color c = (colors == null || colors.get(i) == null) ? Color.YELLOW : colors.get(i);
				rgba[k * 4] = c.getRed() / 255f;
				rgba[k * 4 + 1] = c.getGreen() / 255f;
				rgba[k * 4 + 2] = c.getBlue() / 255f;
				rgba[k * 4 + 3] = c.getAlpha() / 255f;
			}
			final Spots spots = new Spots((float) (2 * defRadius), Color.YELLOW, VisSpots.SHAPE_ROUND, VisSpots.RENDER_FILLED);
			spots.setPoints(centres, diameters, null);
			spots.setColors(rgba);
			spots.setPointShade(VisSpots.SHADE_INDIVIDUAL);
			spots.setName((frame < 0) ? layer : layer + " [t" + frame + "]");
			if (frame > 0) spots.setTimePoint(frame - 1);
			shapes.add(spots);
		});
		synchronized (spotLayers) {
			final List<Spots> old = spotLayers.remove(layer);
			onEDT(() -> {
				if (old != null) b.removeShapes(old);
				if (!shapes.isEmpty()) b.addShapes(new ArrayList<BasicShape>(shapes), layer, false);
				return null;
			});
			if (!shapes.isEmpty()) spotLayers.put(layer, shapes);
		}
		b.repaintBVV();
	}

	/**
	 * Removes a layer added with {@code setAnnotations}.
	 *
	 * @param layer the layer's name
	 * @return true if the layer existed
	 */
	public boolean removeAnnotations(final String layer) {
		final List<Spots> old;
		synchronized (spotLayers) {
			old = spotLayers.remove(layer);
		}
		final BigVolumeBrowser b = getBVB();
		if (old != null && b != null) {
			b.removeShapes(old);
			b.repaintBVV();
		}
		return old != null;
	}

	/** @return the spot layers shown (bookmarks and annotations), by name: one {@link Spots} per frame */
	public Map<String, List<Spots>> getAnnotations() {
		synchronized (spotLayers) {
			final Map<String, List<Spots>> out = new LinkedHashMap<>();
			spotLayers.forEach((k, v) -> out.put(k, new ArrayList<>(v)));
			return out;
		}
	}

	/**
	 * @return the sphere radius used for bookmarks and annotations without a size, in world units: by default
	 *         five times the smallest voxel size of SNT's image (1 without an image)
	 */
	public double getDefaultMarkerRadius() {
		if (defaultMarkerRadius > 0) return defaultMarkerRadius;
		final double size = voxelSize();
		return Double.isNaN(size) ? 1 : 5 * size;
	}

	/**
	 * @return the tube radius of paths without radii (e.g. traced ones), in world units: the "Path radius" of the
	 *         settings in SNT's card, unless set with {@link #setDefaultPathRadius(double)} (NaN without an image:
	 *         BVB's automatic radius)
	 */
	public double getDefaultPathRadius() {
		return (defaultPathRadius > 0) ? defaultPathRadius : settings.getPathSize() * voxelSize();
	}

	/**
	 * Sets the tube radius of paths without radii, in this session. Applies to all trees, also those already shown.
	 *
	 * @param radius in world units; 0 or less goes back to the radius of the settings in SNT's card
	 */
	public void setDefaultPathRadius(final double radius) {
		defaultPathRadius = radius;
		requestPathSizes();
	}

	private double defaultPathRadius;

	/** @return the smallest voxel size of SNT's image, in world units (NaN without an image) */
	double voxelSize() {
		if (snt == null) return Double.NaN;
		final double size = Math.min(snt.getPixelWidth(), Math.min(snt.getPixelHeight(), snt.getPixelDepth()));
		return (size > 0 && Double.isFinite(size)) ? size : Double.NaN;
	}

	// ---- the settings of SNT's card ----

	BvbSettings getSettings() {
		return settings;
	}

	/** opens the settings, or brings them to the front. They belong to BVB's window, which is new after a restart */
	private void showSettings() {
		final BigVolumeBrowser b = getBVB();
		if (b == null) return;
		if (settingsDialog == null || !settingsDialog.isDisplayable() || settingsDialog.getOwner() != b.bvvFrame)
			settingsDialog = new BvbSettingsDialog(b.bvvFrame, this);
		settingsDialog.setVisible(true);
		settingsDialog.toFront();
	}

	/** draws all paths as lines or as tubes: those shown, later ones and the one in progress */
	void setLines(final boolean lines) {
		settings.setLines(lines);
		updatePaths(pathStylePending, this::applyPathStyle);
		if (tracer != null) tracer.showProgress();
	}

	/** sets the radius of tubes (voxels) and the width of lines (pixels), also of a line in progress */
	void setPathSize(final double size) {
		settings.setPathSize(size);
		setDefaultPathRadius(0);
		if (tracer != null) tracer.showProgress();
	}

	void setUsePathRadii(final boolean use) {
		settings.setUsePathRadii(use);
		requestPathSizes();
	}

	void setSpotRadiusVoxels(final double voxels) {
		settings.setSpotRadius(voxels);
		if (tracer != null) tracer.showProgress();
	}

	void setTraceBox(final boolean show, final int voxels) {
		settings.setTraceBox(show);
		settings.setTraceRegionSize(voxels);
		if (tracer != null) tracer.showProgress();
	}

	/** gives all paths shown the radii and the line width of the settings */
	private void requestPathSizes() {
		updatePaths(pathSizesPending, this::applySizes);
	}

	/**
	 * Applies a changed setting to all paths shown, off the EDT: it rebuilds their geometry.
	 *
	 * @param pending whether a round for this setting is waiting to start (which then takes the latest value)
	 */
	private void updatePaths(final AtomicBoolean pending, final Consumer<SkeletonShape> setting) {
		if (!isOpen() || !pending.compareAndSet(false, true)) return;
		new Thread(() -> {
			synchronized (rendered) {
				pending.set(false); // a change from here on needs another round
				for (final Rendered r : rendered.values()) setting.accept(r.shape);
			}
			final BigVolumeBrowser b = getBVB();
			if (b != null) b.repaintBVV();
		}, "SNT BVB path settings").start();
	}

	/**
	 * Only for new paths and when the setting changes: the user can also choose tubes or lines per tree in BVB's own
	 * cards, which syncs and changes of the radii leave as it is.
	 */
	void applyPathStyle(final SkeletonShape shape) {
		shape.setSkeletonRenderMode(settings.isLines() ? SkeletonShape.RENDER_LINES : SkeletonShape.RENDER_TUBES);
	}

	/** the same number as the radius of tubes, but in pixels */
	void applyLineWidth(final SkeletonShape shape) {
		shape.setLineWidth((float) settings.getPathSize());
	}

	/**
	 * Traced paths have no radii: BVB's automatic radius (half the node spacing) would hide them inside the structure
	 * they follow.
	 */
	private void applySizes(final SkeletonShape shape) {
		applyLineWidth(shape);
		shape.setUseRadii(settings.isUsePathRadii());
		final double radius = getDefaultPathRadius();
		if (Double.compare(radius, shape.getDefaultRadius()) != 0) shape.setDefaultRadius(radius);
	}

	/**
	 * Sets the sphere radius used for bookmarks and annotations without a size. Applies to layers set afterwards.
	 *
	 * @param radius in world units; 0 or less restores the default
	 */
	public void setDefaultMarkerRadius(final double radius) {
		defaultMarkerRadius = radius;
	}

	private BookmarkManager bookmarkManager() {
		return (snt == null || snt.getUI() == null) ? null : snt.getUI().getBookmarkManager();
	}

	/** Follows (or stops following) the Bookmark Manager while BVB is open. */
	private void listenToBookmarks(final boolean listen) {
		final BookmarkManager manager = bookmarkManager();
		if (manager == null) return;
		SwingUtilities.invokeLater(() -> {
			if (bookmarkListener != null) manager.removeChangeListener(bookmarkListener);
			bookmarkListener = null;
			if (!listen) return;
			bookmarkListener = this::requestBookmarkSync;
			manager.addChangeListener(bookmarkListener);
		});
	}

	/** Sets BVB's timepoint (0-based) if it differs. Any thread. */
	void setBVBTimepoint(final int t) {
		final BigVolumeBrowser b = getBVB();
		if (b == null || t < 0) return;
		SwingUtilities.invokeLater(() -> {
			if (b.bvvViewer != null && b.bvvViewer.state().getCurrentTimepoint() != t
					&& t < b.bvvViewer.state().getNumTimepoints())
				b.bvvViewer.setTimepoint(t);
		});
	}

	/** Stream mode: SNT's big viewer whose timepoint is linked with BVB's, and its listener */
	private AbstractBigViewer streamViewer;
	private final bdv.viewer.ViewerStateChangeListener streamListener = change -> {
		if (change != bdv.viewer.ViewerStateChange.CURRENT_TIMEPOINT_CHANGED) return;
		final AbstractBigViewer v = streamViewer;
		if (v != null && !v.isDisposed()) setBVBTimepoint(v.getViewerState().getCurrentTimepoint());
	};

	/** Stream mode: links BVB's timepoint with the viewer's, both ways (SNT's frame follows that viewer). */
	private synchronized void linkStreamViewer(final AbstractBigViewer viewer) {
		unlinkStreamViewer();
		streamViewer = viewer;
		final bdv.viewer.SynchronizedViewerState state = viewer.getViewerState();
		state.changeListeners().add(streamListener);
		setBVBTimepoint(state.getCurrentTimepoint());
	}

	private synchronized void unlinkStreamViewer() {
		final AbstractBigViewer v = streamViewer;
		streamViewer = null;
		if (v != null && v.getViewerState() != null) v.getViewerState().changeListeners().remove(streamListener);
	}

	/** Stream mode: shows BVB's timepoint (0-based) in SNT's big viewer. */
	private void setStreamViewerTimepoint(final int t) {
		final AbstractBigViewer v = streamViewer;
		if (v == null || v.isDisposed()) return;
		final bdv.viewer.SynchronizedViewerState state = v.getViewerState();
		if (state.getCurrentTimepoint() != t && t < state.getNumTimepoints())
			SwingUtilities.invokeLater(() -> {
				if (state.getCurrentTimepoint() != t) state.setCurrentTimepoint(t);
			});
	}

	/** Syncs bookmarks on a background thread, once for a burst of changes (e.g. loading a file). */
	private void requestBookmarkSync() {
		if (!isOpen() || !bookmarkSyncPending.compareAndSet(false, true)) return;
		new Thread(() -> {
			try {
				Thread.sleep(100);
			} catch (final InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			bookmarkSyncPending.set(false);
			if (isOpen()) syncBookmarks();
		}, "SNT BVB bookmarks").start();
	}

	private synchronized void sync(final Map<String, Tree> trees) {
		final BigVolumeBrowser b = show();
		// one skeleton per tree, or per tree and frame for time-lapse data
		final Map<String, Part> parts = new LinkedHashMap<>();
		final boolean timeLapse = showPerFrame();
		for (final Map.Entry<String, Tree> e : trees.entrySet()) {
			if (!timeLapse) {
				parts.put(e.getKey(), new Part(e.getValue().list(), -1));
				continue;
			}
			final Map<Integer, List<Path>> byFrame = new TreeMap<>();
			for (final Path p : e.getValue().list())
				byFrame.computeIfAbsent(p.getFrame(), k -> new ArrayList<>()).add(p);
			byFrame.forEach((frame, paths) -> parts.put(e.getKey() + " [t" + frame + "]", new Part(paths, frame - 1)));
		}
		synchronized (rendered) {
			// removed trees
			final List<String> gone = new ArrayList<>();
			for (final String key : rendered.keySet())
				if (!parts.containsKey(key)) gone.add(key);
			for (final String key : gone) b.removeSkeleton(rendered.remove(key).shape);
			// new and changed trees
			for (final Map.Entry<String, Part> e : parts.entrySet()) {
				final Part part = e.getValue();
				final SkeletonData data = toSkeletonData(part.paths);
				if (data.isEmpty()) {
					final Rendered old = rendered.remove(e.getKey());
					if (old != null) b.removeSkeleton(old.shape);
					continue;
				}
				final long geometryHash = geometryHash(part.paths);
				final long colorHash = colorHash(data);
				final Rendered old = rendered.get(e.getKey());
				if (old == null) {
					// zoom onto the paths only when there is nothing else to see: with a volume shown, the view stays
					// where the user is tracing (a zoom when the first path is finished would move it under the mouse)
					final boolean focus = rendered.isEmpty() && images.isEmpty();
					final SkeletonShape shape = b.addSkeleton(e.getKey(), data, focus);
					if (part.timePoint >= 0) shape.setTimePoint(part.timePoint);
					applyPathStyle(shape);
					applySizes(shape);
					rendered.put(e.getKey(), new Rendered(shape, geometryHash, colorHash));
				} else if (old.geometryHash != geometryHash) {
					b.replaceSkeleton(old.shape, data);
					old.geometryHash = geometryHash;
					old.colorHash = colorHash;
				} else if (old.colorHash != colorHash) {
					b.recolorSkeleton(old.shape, colorsOf(data));
					old.colorHash = colorHash;
				}
			}
		}
		b.repaintBVV();
	}

	/**
	 * @return whether paths and bookmarks are shown only at their own frame: for time-lapse data, when SNT's
	 *         "Only active C/T position" option is on (as in SNT's BVV viewer); otherwise at all timepoints
	 */
	private boolean showPerFrame() {
		return snt != null && snt.isShowOnlyActiveCTposPaths() && isTimeLapse();
	}

	/** @return whether SNT's image has several frames */
	boolean isTimeLapse() {
		if (snt == null) return false;
		if (snt.isStreamMode()) {
			final AbstractBigViewer viewer = (snt.getUI() == null) ? null : snt.getUI().getActiveBigViewer();
			final bdv.viewer.SynchronizedViewerState state = (viewer == null || viewer.isDisposed()) ? null : viewer.getViewerState();
			return state != null && state.getNumTimepoints() > 1;
		}
		final ImagePlus imp = snt.getImagePlus();
		return imp != null && imp.getNFrames() > 1;
	}

	private record Part(List<Path> paths, int timePoint) {}

	private static String label(final Tree tree) {
		final String label = tree.getLabel();
		return (label == null || label.isBlank()) ? "Tree " + System.identityHashCode(tree) : label;
	}

	/**
	 * Converts paths to BVB's skeleton data: world coordinates as they are, one branch per path (id =
	 * {@link Path#getID()}), joined to its parent at the branch point, with node radii (0 = BVB's automatic radius),
	 * SWC type and the colours SNT shows: custom path colour, otherwise the (de)selected path colour, with node
	 * colours taking precedence.
	 *
	 * @param paths the paths of one tree (the versions in use, fitted or not)
	 * @return the skeleton data
	 */
	public static SkeletonData toSkeletonData(final Collection<Path> paths) {
		final Map<Path, Integer> ids = new IdentityHashMap<>();
		for (final Path p : paths) ids.put(p, p.getID());
		final SkeletonData data = new SkeletonData();
		for (final Path p : paths) {
			final int n = p.size();
			if (n == 0) continue;
			final double[] xyz = new double[n * 3];
			for (int i = 0; i < n; i++) {
				final Path.PathNode node = p.getNode(i);
				xyz[i * 3] = node.x;
				xyz[i * 3 + 1] = node.y;
				xyz[i * 3 + 2] = node.z;
			}
			double[] radii = null;
			if (p.hasRadii()) {
				radii = new double[n];
				for (int i = 0; i < n; i++) radii[i] = Math.max(0, p.getNodeRadius(i));
			}
			// parent: the path's parent, or the version of it in use (fitted or not)
			int parentId = SkeletonData.NO_PARENT;
			int parentNode = 0;
			Path parent = p.getParentPath();
			if (parent != null && !ids.containsKey(parent) && parent.getFitted() != null && ids.containsKey(parent.getFitted()))
				parent = parent.getFitted();
			if (parent != null && ids.containsKey(parent) && parent.size() > 0 && p.getBranchPointIndex() >= 0) {
				parentId = ids.get(parent);
				parentNode = Math.min(p.getBranchPointIndex(), parent.size() - 1);
			}
			data.addBranch(p.getID(), xyz, radii, colors(p), parentId, parentNode, Math.max(0, p.getSWCType()));
		}
		return data;
	}

	/** ARGB of a path as SNT shows it: one value, or one per node if the path has node colours */
	private static int[] colors(final Path p) {
		final Color pathColor;
		if (p.hasCustomColor()) pathColor = p.getColor();
		else pathColor = p.isSelected() ? SNTPrefs.selectedPathColor() : SNTPrefs.deselectedPathColor();
		final int pathARGB = (pathColor == null) ? 0xFFFFFFFF : pathColor.getRGB();
		if (!p.hasNodeColors()) return new int[] { pathARGB };
		final Color[] nodeColors = p.getNodeColors();
		final int[] argb = new int[nodeColors.length];
		for (int i = 0; i < argb.length; i++)
			argb[i] = (nodeColors[i] == null) ? pathARGB : nodeColors[i].getRGB();
		return argb;
	}

	private static Map<Integer, int[]> colorsOf(final SkeletonData data) {
		final Map<Integer, int[]> out = new HashMap<>();
		for (final SkeletonData.Branch br : data.branches()) {
			final int[] argb = new int[br.size()];
			for (int i = 0; i < argb.length; i++) argb[i] = br.argb(i, 0xFFFFFFFF);
			out.put(br.getId(), argb);
		}
		return out;
	}

	/** Changes when nodes, radii, branches or the joins between them change (not colours). */
	private static long geometryHash(final Collection<Path> paths) {
		long h = 1125899906842597L;
		for (final Path p : paths) {
			h = h * 31 + p.getID();
			h = h * 31 + p.size();
			h = h * 31 + p.getSWCType();
			h = h * 31 + p.getBranchPointIndex();
			final Path parent = p.getParentPath();
			h = h * 31 + (parent == null ? -1 : parent.getID());
			for (int i = 0; i < p.size(); i++) {
				final Path.PathNode node = p.getNode(i);
				h = h * 31 + Double.hashCode(node.x);
				h = h * 31 + Double.hashCode(node.y);
				h = h * 31 + Double.hashCode(node.z);
				h = h * 31 + Double.hashCode(node.getRadius());
			}
		}
		return h;
	}

	private static long colorHash(final SkeletonData data) {
		long h = 17;
		for (final SkeletonData.Branch br : data.branches()) {
			h = h * 31 + br.getId();
			for (int i = 0; i < br.size(); i++) h = h * 31 + br.argb(i, 0);
		}
		return h;
	}

	private static <T> T onEDT(final Supplier<T> job) {
		if (SwingUtilities.isEventDispatchThread()) return job.get();
		final List<T> out = new ArrayList<>(1);
		try {
			SwingUtilities.invokeAndWait(() -> out.add(job.get()));
		} catch (final InterruptedException e) {
			Thread.currentThread().interrupt();
			return null;
		} catch (final InvocationTargetException e) {
			throw new RuntimeException(e.getCause());
		}
		return out.getFirst();
	}

	/** SNT's part of the BVB window: a card with a sync button, re-added after BVB restarts. */
	private class Host implements BVBHost {

		@Override
		public void install(final BigVolumeBrowser b) {
			// SNT adds the data: these two would only push SNT's card out of sight
			b.setCardExpanded(BVBCards.CARD_ADD_VOLUMES, false);
			b.setCardExpanded(BVBCards.CARD_ADD_SHAPES, false);
			if (snt == null) return;
			// sync: as the sync button of SNT's BVV viewer (icon a bit smaller, it looks large)
			final JButton sync = BvbTracer.actionButton(IconFactory.GLYPH.SYNC, BvbTracer.ICON_SCALE * .9f,
					"Sync with SNT: reload the paths of the Path Manager and the bookmarks",
					() -> new Thread(Bvb.this::sync, "SNT BVB sync").start());
			final JButton options = BvbTracer.actionButton(IconFactory.GLYPH.SLIDERS, BvbTracer.ICON_SCALE * .9f,
					"<html>Settings: path radius, click spots, centering the view on clicks,<br>and clipping or zooming to a region while tracing", Bvb.this::showSettings);
			final JComponent panel = tracer().controls(options, sync);
			b.addCard("SNT", panel, true);
			// clicks on the canvas trace (the canvas is new after a restart)
			tracer().attach(b);
		}

		@Override
		public String getRestartBlockReason() {
			return tracer == null ? null : tracer.restartBlockReason();
		}

		@Override
		public void timePointChanged(final int timePoint) {
			setStreamViewerTimepoint(timePoint);
		}

		@Override
		public void bvbRestarted() {
			// skeletons are kept by BVB across restarts; the window is new
			final Runnable r = restartListener;
			if (r != null) r.run();
		}

		@Override
		public void bvbClosed() {
			if (tracer != null) tracer.detach();
			synchronized (rendered) {
				rendered.clear();
			}
			synchronized (spotLayers) {
				spotLayers.clear();
			}
			listenToBookmarks(false);
			unlinkStreamViewer();
		}
	}
}
