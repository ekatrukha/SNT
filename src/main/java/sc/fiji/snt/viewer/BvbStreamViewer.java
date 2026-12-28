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
import java.awt.Component;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.swing.Action;
import javax.swing.InputMap;
import javax.swing.JFrame;
import javax.swing.JSplitPane;

import bdv.util.RandomAccessibleIntervalSource;
import bdv.util.RandomAccessibleIntervalSource4D;
import bdv.viewer.Source;
import bdv.viewer.SourceAndConverter;
import bdv.viewer.animate.SimilarityTransformAnimator;
import bvb.core.BigVolumeBrowser;
import bvb.core.BVBSettings;
import bvb.gui.CenterZoomBVV;
import bvvpg.core.VolumeViewerPanel;
import bvvpg.vistools.BvvStackSource;
import ij.ImagePlus;
import mpicbg.spim.data.generic.AbstractSpimData;
import net.imagej.ImgPlus;
import net.imagej.axis.Axes;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.RealInterval;
import net.imglib2.RealPoint;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.NumericType;
import net.imglib2.view.Views;
import sc.fiji.snt.BookmarkManager;
import sc.fiji.snt.SNT;
import sc.fiji.snt.SNTUtils;
import sc.fiji.snt.Tree;
import sc.fiji.snt.gui.GuiUtils;
import sc.fiji.snt.util.BigDataUtils;
import sc.fiji.snt.util.BoundingBox;
import sc.fiji.snt.util.ImpUtils;

/**
 * BigVolumeBrowser (BVB) as SNT's stream viewer ("SNT Stream"): the viewer the Big Data loader opens when its viewer
 * type is BVB. Like {@link Bvv} and {@link Bdv}, it is an {@link AbstractBigViewer}, so the parts of SNT that work
 * with the stream viewer (Bookmark Manager, seeds, notes, the 3D tab, ...) work with BVB.
 * <p>
 * The work is done by a {@link Bvb}, as when BVB is opened from SNT's 3D tab:
 * </p>
 * <ul>
 * <li>the data is shown by BVB, sharing the sources SNT resolved (nothing is loaded twice);</li>
 * <li>the paths of the Path Manager are BVB skeletons ({@link Bvb#syncPathManagerList()});</li>
 * <li>bookmarks, seeds and other markers are BVB spots ({@link BvbAnnotations});</li>
 * <li>tracing is by clicks in BVB ({@link BvbTracer}), not by an {@link AbstractTracer}.</li>
 * </ul>
 * <p>
 * Not available yet: SNT's secondary layer (BVB cannot remove an image it shows), saving and loading viewer settings
 * (BVB saves its own scene), the path offset, and SNT's own context menu and edit mode (BVB has its right-click menu,
 * {@link BvbMenu}).
 * </p>
 * <p>
 * BVB is an optional dependency: check {@link sc.fiji.snt.util.Integration#BVB} before using this class.
 * </p>
 */
public class BvbStreamViewer extends AbstractBigViewer {

	static { net.imagej.patcher.LegacyInjector.preinit(); } // required for _every_ class that imports ij. classes

	private final Bvb bvb;
	private final BvbAnnotations annotations;
	/** labels of the trees added with {@code add(...)} (not from the Path Manager) shown in BVB */
	private final Set<String> shownOverlayTrees = new HashSet<>();

	/**
	 * Creates a viewer tethered to SNT, as the Big Data loader does with tracing enabled.
	 *
	 * @param snt the SNT instance
	 */
	public BvbStreamViewer(final SNT snt) {
		super(snt);
		bvb = new Bvb(snt);
		annotations = new BvbAnnotations(bvb);
	}

	/** Creates a viewer that only shows data and trees (no tracing). */
	public BvbStreamViewer() {
		this(null);
	}

	/** @return the {@link Bvb} that does the work (paths, markers, tracing) */
	public Bvb getBvb() {
		return bvb;
	}

	/** @return the BVB window, or null if it was not opened yet or was closed */
	public BigVolumeBrowser getBVB() {
		return bvb.getBVB();
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Data
	// ---------------------------------------------------------------------------------------------------------------

	/**
	 * Shows a dataset (BDV XML/HDF5, IMS, ...) and records its path.
	 *
	 * @param spimData   the dataset
	 * @param sourcePath its file path or URL, or null
	 * @return the BVB sources added, one per setup
	 */
	public List<BvvStackSource<?>> show(final AbstractSpimData<?> spimData, final String sourcePath) {
		window();
		registerDatasetPath(spimData, sourcePath);
		return shown(bvb.showSpimData(spimData, groupName(sourcePath)));
	}

	/**
	 * Shows the sources of an N5 or OME-Zarr container and records its path.
	 *
	 * @param n5Sources  the sources
	 * @param sourcePath the container's path or URL, or null
	 * @return the BVB sources added, one per channel
	 */
	public List<BvvStackSource<?>> show(final BigDataUtils.N5Sources n5Sources, final String sourcePath) {
		window();
		registerDatasetPath(n5Sources, sourcePath);
		final String name = (n5Sources.name() == null || n5Sources.name().isBlank()) ? groupName(sourcePath) : n5Sources.name();
		return shown(bvb.showSources(n5Sources.sources(), name));
	}

	/**
	 * Shows an image, one source per channel, with its calibration. The data is shared, not copied.
	 *
	 * @param img the image, with axes X, Y and optionally Z, channel and (last) time
	 * @return the BVB sources added, one per channel
	 */
	public List<BvvStackSource<?>> show(final ImgPlus<?> img) {
		window();
		final String name = (img.getName() == null) ? "Image" : img.getName();
		if (dims == null || cal == null) readCalibration(img); // its sources have no voxel size
		return shown(bvb.showSourceList(ImgPlusSources.of(img), name));
	}

	/**
	 * Opens data from a path or URI with BVB's own reader (BDV XML/HDF5, OME-Zarr, N5, or anything Bio-Formats
	 * reads), e.g. for a dataset SNT could not resolve.
	 *
	 * @param location the file path or URI
	 * @throws java.io.IOException if it cannot be read
	 */
	public void open(final String location) throws java.io.IOException {
		window();
		final int before = bvb.getImageSources().size();
		bvb.showImage(location);
		final List<BvvStackSource<?>> all = bvb.getImageSources();
		shown(all.subList(before, all.size()));
	}

	@Override
	protected void showDataset(final Object source, final String path) {
		if (source instanceof AbstractSpimData<?> sd) show(sd, path);
		else if (source instanceof BigDataUtils.N5Sources n5) show(n5, path);
		else throw new IllegalArgumentException("Not a streamable dataset: " + path);
	}

	/** After data was added: calibration from the first source, and display ranges from the data. */
	private List<BvvStackSource<?>> shown(final List<BvvStackSource<?>> added) {
		if (added.isEmpty()) return added;
		if (dims == null || cal == null) readCalibration(added.getFirst().getSources().getFirst().getSpimSource());
		for (final BvvStackSource<?> s : added) setInitialRange(s);
		return added;
	}

	/** percentiles of each volume shown at first, see {@link #setInitialRange(BvvStackSource)} */
	private static final double INITIAL_LOW = 1, INITIAL_HIGH = 99.9;
	/** the most voxels of the resolution level the first display range is taken from */
	private static final long INITIAL_LEVEL_VOXELS = 8_000_000;

	/**
	 * The display range a source starts with: from the 1st to the 99.9th percentile of the whole volume (sampled), at
	 * the finest resolution level of at most {@value #INITIAL_LEVEL_VOXELS} voxels (or the coarsest). Neurons fill a
	 * small part of a volume: SNT's auto-brightness takes the plane through the view (BDV's way) or the 99th
	 * percentile, mostly background in 3D, and the data looks saturated, hiding the paths inside it. The coarsest level
	 * of a pyramid would be too dim a guide: averaging thins out bright, thin structures (in a 2869 x 2869 x 185
	 * volume of microtubules the 99.9th percentile is 209 at level 4, 297 at level 3, about 400 at levels 0 to 2).
	 */
	/** @return the finest level of at most {@value #INITIAL_LEVEL_VOXELS} voxels, or the coarsest */
	private static int initialLevel(final Source<?> src) {
		final int coarsest = src.getNumMipmapLevels() - 1;
		for (int level = 0; level < coarsest; level++)
			if (src.getSource(0, level).size() <= INITIAL_LEVEL_VOXELS) return level;
		return coarsest;
	}

	@SuppressWarnings("unchecked")
	private void setInitialRange(final BvvStackSource<?> bs) {
		final Source<?> src = bs.getSources().getFirst().getSpimSource();
		if (!(src.getType() instanceof net.imglib2.type.numeric.RealType)) return;
		try {
			final RandomAccessibleInterval<? extends net.imglib2.type.numeric.RealType<?>> rai =
					(RandomAccessibleInterval<? extends net.imglib2.type.numeric.RealType<?>>) src.getSource(0, initialLevel(src));
			final double low = sc.fiji.snt.util.ImgUtils.computePercentile(rai, INITIAL_LOW);
			final double high = sc.fiji.snt.util.ImgUtils.computePercentile(rai, INITIAL_HIGH);
			if (high > low) bs.setDisplayRange(low, high); // BVB's way: the opacity range follows, see applyAutoBrightness
		} catch (final RuntimeException ex) {
			SNTUtils.log("BVB: no initial display range for " + src.getName() + ": " + ex.getMessage());
		}
	}

	/** Dimensions, voxel size and unit of a source, at timepoint 0 and full resolution. */
	private void readCalibration(final Source<?> src) {
		try {
			final RandomAccessibleInterval<?> itvl = src.getSource(0, 0);
			dims = new long[] { itvl.dimension(0), itvl.dimension(1), itvl.numDimensions() > 2 ? itvl.dimension(2) : 1 };
			final mpicbg.spim.data.sequence.VoxelDimensions vd = src.getVoxelDimensions();
			if (vd != null) {
				cal = new double[] { vd.dimension(0), vd.dimension(1), vd.dimension(2) };
				calUnit = (vd.unit() != null && !vd.unit().isBlank()) ? BoundingBox.sanitizedUnit(vd.unit()) : "pixel";
			}
		} catch (final RuntimeException ignored) {
			// never break showing data for a metadata hiccup
		}
	}

	/** Dimensions, voxel size and unit of an image (axes X, Y, and Z if it has one). */
	private void readCalibration(final ImgPlus<?> img) {
		final int[] axes = { img.dimensionIndex(Axes.X), img.dimensionIndex(Axes.Y), img.dimensionIndex(Axes.Z) };
		dims = new long[3];
		cal = new double[3];
		for (int d = 0; d < 3; d++) {
			dims[d] = (axes[d] >= 0) ? img.dimension(axes[d]) : 1;
			cal[d] = (axes[d] >= 0) ? img.averageScale(axes[d]) : 1;
		}
		final String unit = (axes[0] >= 0 && img.axis(axes[0]) != null) ? img.axis(axes[0]).unit() : null;
		calUnit = (unit == null || unit.isBlank()) ? "pixel" : BoundingBox.sanitizedUnit(unit);
	}

	private static String groupName(final String path) {
		return (path == null || path.isBlank()) ? "SNT Stream data" : SNTUtils.getLastElement(path);
	}

	/** Opens the BVB window once, and tethers it (and the windows of later BVB restarts) to SNT. */
	private BigVolumeBrowser window() {
		final boolean opening = bvb.getBVB() == null;
		final BigVolumeBrowser b = bvb.show();
		if (opening) {
			bvb.setRestartListener(this::tether);
			tether();
		}
		return b;
	}

	private void tether() {
		if (snt != null && snt.getUI() != null) snt.getUI().setBvbStream(this);
	}

	/**
	 * Lets the caller decide what closing the window does (in stream mode, SNT asks whether to quit): the window no
	 * longer closes by itself, and no longer stops rendering as soon as it is asked to close (the frame's own
	 * listener does that, even when the close is then cancelled). BVB's own listeners stay. Call it on each new window
	 * (after a BVB restart too).
	 */
	public void handOverWindowClosing() {
		final JFrame frame = getViewerFrame();
		if (frame == null) return;
		frame.setDefaultCloseOperation(javax.swing.WindowConstants.DO_NOTHING_ON_CLOSE);
		for (final java.awt.event.WindowListener wl : frame.getWindowListeners()) {
			if (wl.getClass().getEnclosingClass() == bvvpg.core.VolumeViewerFrame.class) frame.removeWindowListener(wl);
		}
	}

	/**
	 * Shows the image SNT traces on (its current channel and frame), if no data is shown yet: the data SNT streams is
	 * normally shown when the viewer opens.
	 */
	@Override
	public void showLoadedData() {
		if (snt == null) throw new IllegalArgumentException("Only available in SNT-tethered instances");
		if (!bvb.getImageSources().isEmpty()) return;
		if (!snt.accessToValidImageData()) throw new IllegalArgumentException("No valid image data available");
		final RandomAccessibleInterval<?> data = snt.getLoadedData();
		final AffineTransform3D t = new AffineTransform3D();
		t.set(snt.getPixelWidth(), 0, 0, 0, 0, snt.getPixelHeight(), 0, 0, 0, 0, snt.getPixelDepth(), 0);
		final String label = String.format("Tracing Data (Main image): C%d, T%d", snt.getChannel(), snt.getFrame());
		window();
		shown(bvb.showSourceList(List.of(ImgPlusSources.source(data, t, label)), label));
	}

	/** Not available yet: BVB cannot remove an image it shows, so the secondary layer could not be replaced. */
	@Override
	public void showSecondaryData() {
		showViewerMessage("The secondary layer cannot be shown in BVB yet");
	}

	@Override
	public void hideSecondaryData() {
		// never shown
	}

	@Override
	public void updateSecondaryLayerIndicator() {
		// no indicator
	}

	@Override
	protected void addSceneSource(final Source<?> source, final double min, final double max) {
		final BigVolumeBrowser b = window();
		final List<BvvStackSource<?>> added = bvb.showSourceList(List.of(source), source.getName());
		for (final BvvStackSource<?> s : added) s.setDisplayRange(min, max);
		b.repaintBVV();
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Paths and markers
	// ---------------------------------------------------------------------------------------------------------------

	/**
	 * Updates BVB: the paths of the Path Manager (in a background sync), and the trees added with
	 * {@code add(...)}, then the markers.
	 */
	@Override
	public void syncOverlays() {
		if (isDisposed() || !bvb.isOpen()) return;
		syncOverlayTrees();
		if (snt != null) bvb.requestSync();
		annotations.updateScene();
	}

	/** Trees added with {@code add(...)}, not from the Path Manager: shown, updated or removed in BVB. */
	private void syncOverlayTrees() {
		final List<Tree> toShow = new ArrayList<>();
		final Set<String> labels = new HashSet<>();
		synchronized (renderedTreesLock) {
			for (final Map.Entry<String, Tree> e : renderedTrees.entrySet()) {
				if (snt != null && !overlayLabels.contains(e.getKey())) continue; // from the Path Manager: Bvb's sync
				toShow.add(e.getValue());
				labels.add(e.getValue().getLabel());
			}
		}
		final List<String> gone;
		synchronized (shownOverlayTrees) {
			gone = new ArrayList<>(shownOverlayTrees);
			gone.removeAll(labels);
			shownOverlayTrees.clear();
			shownOverlayTrees.addAll(labels);
		}
		for (final String label : gone) {
			final Tree t = new Tree();
			t.setLabel(label);
			bvb.removeTree(t);
		}
		toShow.forEach(bvb::addTree);
	}

	@Override
	public AbstractBigViewer.AnnotationOverlay annotations() {
		return annotations;
	}

	@Override
	protected BookmarkManager createMarkerManager() {
		return new BookmarkManager(this);
	}

	/** @return BVB's default marker radius, in world units (BVB draws markers as spheres) */
	@Override
	public float getDefaultMarkerSize() {
		return (float) bvb.getDefaultMarkerRadius();
	}

	@Override
	public Color getDefaultMarkerColor() {
		return null; // the Bookmark Manager's own color cycle
	}

	/** Paths are BVB skeletons: always shown (BVB's data panel hides them). */
	@Override
	protected boolean isPathRenderingEnabled() {
		return true;
	}

	@Override
	protected void setPathRenderingEnabled(final boolean enabled) {
		// BVB's data panel shows and hides skeletons
	}

	/** Kept in the rendering options only: BVB's render settings decide how paths look. */
	@Override
	public void setDisplayRadii(final boolean display) {
		renderingOptions.setDisplayRadii(display);
	}

	/** Not available yet: kept in the rendering options only. */
	@Override
	public void setPathOverlayOffset(final double offsetX, final double offsetY, final double offsetZ) {
		renderingOptions.pathOffset = (offsetX == 0 && offsetY == 0 && offsetZ == 0)
				? null : sc.fiji.snt.util.SNTPoint.of(offsetX, offsetY, offsetZ);
	}

	// ---------------------------------------------------------------------------------------------------------------
	// The window, the view and the display
	// ---------------------------------------------------------------------------------------------------------------

	private VolumeViewerPanel panel() {
		final BigVolumeBrowser b = bvb.getBVB();
		return (b == null) ? null : b.bvvViewer;
	}

	@Override
	public JFrame getViewerFrame() {
		final BigVolumeBrowser b = bvb.getBVB();
		return (b == null) ? null : b.bvvFrame;
	}

	@Override
	protected JSplitPane getViewerSplitPanel() {
		final BigVolumeBrowser b = bvb.getBVB();
		return (b == null) ? null : b.bvvFrame.getSplitPanel();
	}

	@Override
	public int getViewerWidth() {
		final VolumeViewerPanel p = panel();
		return (p == null) ? 0 : p.getDisplayComponent().getWidth();
	}

	@Override
	public int getViewerHeight() {
		final VolumeViewerPanel p = panel();
		return (p == null) ? 0 : p.getDisplayComponent().getHeight();
	}

	@Override
	public Component getViewerCanvas() {
		final VolumeViewerPanel p = panel();
		return (p == null) ? null : p.getDisplayComponent();
	}

	/** Paints the canvas into an image. Not on the Swing thread. */
	@Override
	public ImagePlus snapshot() {
		final Component canvas = getViewerCanvas();
		if (canvas == null) return null;
		try {
			awaitRender(this::repaint, 150);
		} catch (final InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return ImpUtils.fromComponent("BVB Snapshot", canvas);
	}

	@Override
	protected void awaitRender(final Runnable trigger, final long settleMillis) throws InterruptedException {
		final VolumeViewerPanel p = panel();
		if (p == null) {
			trigger.run();
			return;
		}
		final java.util.concurrent.atomic.AtomicLong lastRender = new java.util.concurrent.atomic.AtomicLong(-1);
		final bdv.viewer.TransformListener<AffineTransform3D> listener = t -> lastRender.set(System.nanoTime());
		p.renderTransformListeners().add(listener);
		try {
			trigger.run();
			final long quietNanos = settleMillis * 1_000_000L;
			final long deadline = System.nanoTime() + 5_000_000_000L;
			while (System.nanoTime() < deadline) {
				final long last = lastRender.get();
				if (last > 0 && System.nanoTime() - last > quietNanos) break;
				Thread.sleep(25);
			}
			Thread.sleep(50); // the canvas paint to finish
		} finally {
			p.renderTransformListeners().remove(listener);
		}
	}

	@Override
	public AffineTransform3D getViewerTransform() {
		final AffineTransform3D t = new AffineTransform3D();
		final VolumeViewerPanel p = panel();
		if (p != null) p.state().getViewerTransform(t);
		return t;
	}

	@Override
	public void setViewerTransform(final AffineTransform3D target, final long durationMs) {
		final VolumeViewerPanel p = panel();
		if (p == null) return;
		if (durationMs <= 0) p.state().setViewerTransform(target);
		else p.setTransformAnimator(new SimilarityTransformAnimator(getViewerTransform(), target, 0, 0, durationMs));
	}

	@Override
	public void showViewerMessage(final String msg) {
		final VolumeViewerPanel p = panel();
		if (p != null) p.showMessage(msg);
	}

	/** Fits all that BVB shows (data, paths, markers) into the view. */
	@Override
	public void resetView() {
		final BigVolumeBrowser b = bvb.getBVB();
		if (b == null) return;
		final RealInterval all = CenterZoomBVV.getIntervalFromObjectsList(b, CenterZoomBVV.getAllVisibleObjects(b));
		if (all != null) CenterZoomBVV.focusAnimateOnInterval(b, all, BVBSettings.dFocusScreenFraction);
	}

	@Override
	public boolean isOpen() {
		return bvb.isOpen();
	}

	@Override
	public void repaint() {
		final BigVolumeBrowser b = bvb.getBVB();
		if (b != null) b.repaintBVV();
	}

	@Override
	public void getGlobalMouseCoordinates(final RealPoint pos) {
		final VolumeViewerPanel p = panel();
		if (p != null) p.getGlobalMouseCoordinates(pos);
	}

	@Override
	public void addMouseListenerToDisplay(final java.awt.event.MouseListener ml) {
		final Component c = getViewerCanvas();
		if (c != null) c.addMouseListener(ml);
	}

	@Override
	protected org.scijava.ui.behaviour.util.InputActionBindings getKeybindings() {
		final BigVolumeBrowser b = bvb.getBVB();
		return (b == null) ? null : b.getKeybindings();
	}

	@Override
	protected Action getViewerAction(final String name) {
		final org.scijava.ui.behaviour.util.InputActionBindings kb = getKeybindings();
		return (kb == null) ? null : kb.getConcatenatedActionMap().get(name);
	}

	@Override
	protected void showShortcuts(final GuiUtils gui) {
		final org.scijava.ui.behaviour.util.InputActionBindings kb = getKeybindings();
		if (kb == null) return;
		gui.showKeyboardShortcuts(new InputMap[] { kb.getConcatenatedInputMap() }, kb.getConcatenatedActionMap());
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Sources, timepoints and display ranges
	// ---------------------------------------------------------------------------------------------------------------

	@Override
	protected bdv.viewer.SynchronizedViewerState getViewerState() {
		final VolumeViewerPanel p = panel();
		return (p == null) ? null : p.state();
	}

	@Override
	protected bdv.viewer.ConverterSetups getConverterSetups() {
		final VolumeViewerPanel p = panel();
		return (p == null) ? null : p.getConverterSetups();
	}

	@Override
	protected SourceAndConverter<?> getCurrentSource() {
		final VolumeViewerPanel p = panel();
		return (p == null) ? null : p.state().getCurrentSource();
	}

	@Override
	public int getCurrentTimepoint() {
		final VolumeViewerPanel p = panel();
		return (p == null) ? 1 : p.state().getCurrentTimepoint() + 1;
	}

	@Override
	public void setCurrentTimepoint(final int timepoint) {
		final VolumeViewerPanel p = panel();
		if (p != null) p.setTimepoint(Math.max(0, timepoint - 1));
	}

	/** Reads the calibration of the current source (SNT's own calibration is set when the data is loaded). */
	@Override
	public void resyncCalibrationFromActiveSource() {
		final SourceAndConverter<?> current = getCurrentSource();
		if (current != null) readCalibration(current.getSpimSource());
	}

	@Override
	protected void applyAutoBrightness(final BrightnessScope scope) {
		final VolumeViewerPanel p = panel();
		if (p == null) return;
		ViewerSettingsUtils.applyBrightnessScope(scope, p.state(), p.getConverterSetups(), getCurrentSource(), "BVB");
		// The ranges computed above are set again the way BVB sets them: in BVB the opacity (alpha) range follows the
		// display range only then. Otherwise it stays at the full range of the pixel type, and dim data is transparent
		for (final BvvStackSource<?> s : bvb.getImageSources()) {
			final bdv.tools.brightness.ConverterSetup cs = s.getConverterSetups().getFirst();
			s.setDisplayRange(cs.getDisplayRangeMin(), cs.getDisplayRangeMax());
		}
	}

	// ---------------------------------------------------------------------------------------------------------------
	// Settings and disposal
	// ---------------------------------------------------------------------------------------------------------------

	@Override
	protected String getSettingsTag() {
		return "bvb";
	}

	/** Not available yet: BVB saves and loads its own scene. */
	@Override
	protected void loadViewerSettings(final String path) {
		throw new UnsupportedOperationException("Use BVB's own scene loading");
	}

	/** Not available yet: BVB saves and loads its own scene. */
	@Override
	protected void saveViewerSettings(final String path) {
		throw new UnsupportedOperationException("Use BVB's own scene saving");
	}

	@Override
	protected void disposeViewer() {
		SNTUtils.log("BVB: disposing stream viewer");
		bvb.setRestartListener(null);
		bvb.dispose();
	}

	/**
	 * An image as BDV sources: one per channel, with the image's calibration. The data is wrapped, not copied.
	 */
	static final class ImgPlusSources {

		private ImgPlusSources() {
		}

		/**
		 * @param img an image with axes X, Y and optionally Z, channel and time (time is used only as the last axis,
		 *            as SNT's other viewers do)
		 * @return one source per channel
		 */
		@SuppressWarnings({ "unchecked", "rawtypes" })
		static List<Source<?>> of(final ImgPlus<?> img) {
			final AffineTransform3D t = new AffineTransform3D();
			final int x = img.dimensionIndex(Axes.X), y = img.dimensionIndex(Axes.Y), z = img.dimensionIndex(Axes.Z);
			t.set(x >= 0 ? img.averageScale(x) : 1, 0, 0, 0, 0, y >= 0 ? img.averageScale(y) : 1, 0, 0, 0, 0,
					z >= 0 ? img.averageScale(z) : 1, 0);
			final String title = (img.getName() == null) ? "Image" : img.getName();
			final int c = img.dimensionIndex(Axes.CHANNEL);
			final int time = img.dimensionIndex(Axes.TIME);
			final boolean timeLast = time >= 0 && time == img.numDimensions() - 1;
			final int nC = (c >= 0) ? (int) img.dimension(c) : 1;
			final List<Source<?>> out = new ArrayList<>(nC);
			for (int ch = 0; ch < nC; ch++) {
				RandomAccessibleInterval rai = (c >= 0) ? Views.hyperSlice((RandomAccessibleInterval) img, c, ch) : img;
				if (z < 0) rai = Views.addDimension(rai, 0, 0); // XY(T) -> XY(T)Z
				if (z < 0 && timeLast) rai = Views.moveAxis(rai, rai.numDimensions() - 1, 2); // XYTZ -> XYZT
				final String name = (nC > 1) ? title + " [C" + (ch + 1) + "]" : title;
				out.add(timeLast ? new RandomAccessibleIntervalSource4D(rai, (NumericType) img.firstElement(), t, name)
						: new RandomAccessibleIntervalSource(rai, (NumericType) img.firstElement(), t, name));
			}
			return out;
		}

		/** A 3D image as one source, with a calibration transform. */
		@SuppressWarnings({ "unchecked", "rawtypes" })
		static Source<?> source(final RandomAccessibleInterval<?> rai, final AffineTransform3D t, final String name) {
			final Object type = rai.getType();
			return new RandomAccessibleIntervalSource((RandomAccessibleInterval) rai, (NumericType) type, t, name);
		}
	}
}
