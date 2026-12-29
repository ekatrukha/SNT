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

import java.awt.AWTEvent;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.EventQueue;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.ActionMap;
import javax.swing.Box;
import javax.swing.ButtonGroup;
import javax.swing.InputMap;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JToggleButton;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.text.JTextComponent;

import bvb.core.BigVolumeBrowser;
import bvb.picking.SkeletonPick;
import bvb.picking.VolumePick;
import bvb.shapes.SkeletonData;
import bvb.shapes.SkeletonShape;
import bvvpg.vistools.BvvStackSource;
import ij.measure.Calibration;
import sc.fiji.snt.Path;
import sc.fiji.snt.SNT;
import sc.fiji.snt.SNTUI;
import sc.fiji.snt.SearchProgressCallback;
import sc.fiji.snt.gui.IconFactory;
import sc.fiji.snt.tracing.SearchInterface;
import sc.fiji.snt.util.PointInImage;

/**
 * Tracing by clicking in BigVolumeBrowser, with SNT's tracing modes (as in SNT's BVV viewer):
 * <ul>
 * <li>a click lands in SNT's tracing channel as it is rendered (BVB's volume picking: maximum intensity,
 * volumetric or surface, clipping), the first click starts a path, the next ones add segments, traced by SNT
 * (A* in interactive mode, straight lines in manual mode);</li>
 * <li>on a time-lapse, SNT traces on the frame BVB shows ({@link BvbFrameLoader});</li>
 * <li>a double-click finishes the path and adds it to the Path Manager; Alt+click on an existing path starts
 * a branch from it (BVB's skeleton picking: the branch id is the path id);</li>
 * <li>the path in progress shows as a transient skeleton in BVB; while it exists, BVB does not restart.</li>
 * </ul>
 */
class BvbTracer extends MouseAdapter {

	/** a click that moved less than this (pixels) between press and release, not a drag (rotation) */
	private static final int CLICK_TOLERANCE_PX = 4;
	/** longest wait for a requested sync before picking a path (one finished a moment ago may not be in BVB yet) */
	private static final long SYNC_WAIT_MS = 3000;

	/** colour of the path in progress */
	private static final int PROGRESS_ARGB = new Color(0, 255, 255).getRGB();

	enum Mode { NONE, MANUAL, INTERACTIVE }

	private final SNT snt;
	private final Bvb viewer;
	private final BvbMenu menu;
	private volatile Mode mode = Mode.NONE;
	// the tracing mode a Space tap turns back on
	private Mode lastTracingMode = Mode.MANUAL;
	private final EnumMap<Mode, JToggleButton> modeButtons = new EnumMap<>(Mode.class);
	// Space: a tap toggles tracing, a hold pauses it until released
	private static final int SPACE_HOLD_MS = 200; // as SNT's BVV viewer
	private static final String KEYS_ID = "snt";
	private boolean spaceDown;
	private Mode heldFrom; // the mode a Space hold paused, null when nothing is paused
	private Timer spaceTimer;

	// the path in progress: tempPath holds the traced segments, previousNode the last click
	private Path tempPath;
	private Path.PathNode previousNode;
	// "Continue extending": the finished path the traced segments are appended to when the path is finished
	private Path extending;
	private PointInImage forkPoint;
	private final Deque<Integer> segmentSizes = new ArrayDeque<>();
	private volatile boolean computing;
	private volatile boolean pendingFinish;
	/** counts the paths in progress, so that a segment that arrives after its path was discarded is ignored */
	private int pathCount;
	/** the frame (1-based) of the path in progress */
	private int pathFrame = 1;
	private final BvbFrameLoader frames;
	/** the last single click: the first half of a double-click, if one follows */
	private TracingClick lastClick;
	private volatile Future<?> search;
	private SkeletonShape progress;

	private Point pressPoint;
	// the last mouse position on BVB's canvas, for the G keys (the path nearest the cursor)
	private volatile Point mousePoint;
	private boolean pressAltDown, pressShiftDown;
	private BigVolumeBrowser attachedTo;
	private JProgressBar status;
	private JButton cancel;

	BvbTracer(final SNT snt, final Bvb viewer) {
		this.snt = snt;
		this.viewer = viewer;
		this.menu = new BvbMenu(snt, this);
		this.frames = new BvbFrameLoader(snt, viewer);
	}

	// ---- controls in SNT's card ----

	/**
	 * icon sizes: those of SNT's BVV toolbar (1.1 for the main buttons, 0.9 for the status row), 20% larger to
	 * match the size of BVB's own icons
	 */
	static final float ICON_SCALE = 1.1f * 1.2f, SMALL_ICON_SCALE = .9f * 1.2f;

	/**
	 * SNT's card, laid out like the "SNT Controls" card of SNT's BVV viewer: a flat toolbar with the tracing
	 * modes on the left and the given buttons (sync) on the right, and below it a row with undo, finish and
	 * discard, the tracing status and a cancel button for the search.
	 *
	 * @param trailing buttons for the right end of the toolbar
	 */
	JComponent controls(final JComponent... trailing) {
		final JToolBar modes = AbstractBigViewer.createToolbar();
		modes.setFloatable(false);
		final ButtonGroup group = new ButtonGroup();
		modes.add(modeButton(group, Mode.NONE, IconFactory.GLYPH.HAND, "<html>No tracing: click a path to select it,<br>Shift+click to add it to the selection or remove it.<br>"
				+ "In any mode, G selects the path nearest the mouse, Shift+G adds it,<br>Alt+G deselects the last one, Shift+Alt+G all.<br>"
				+ "Space toggles tracing; hold it to pause tracing"));
		modes.add(modeButton(group, Mode.MANUAL, IconFactory.GLYPH.PEN, "<html>Manual tracing: click to add straight segments,<br>"
				+ "double-click to finish, Alt+click on a path to branch from it"));
		modes.add(modeButton(group, Mode.INTERACTIVE, IconFactory.GLYPH.ROUTE, "<html>Interactive tracing: click to add segments traced by SNT's search,<br>"
				+ "double-click to finish, Alt+click on a path to branch from it"));
		modes.addSeparator();
		modes.add(Box.createHorizontalGlue());
		modes.addSeparator();
		for (final JComponent c : trailing) modes.add(c);
		final JPanel panel = new JPanel(new BorderLayout());
		panel.add(modes, BorderLayout.NORTH);
		panel.add(statusRow(), BorderLayout.SOUTH);
		return panel;
	}

	/** undo, finish, discard | status | cancel, as the tracing status row of SNT's BVV viewer */
	private JComponent statusRow() {
		final JToolBar row = new JToolBar();
		row.setFloatable(false);
		row.add(actionButton(IconFactory.GLYPH.TAPE, SMALL_ICON_SCALE,
				"<html>Continue extending the selected path:<br>clicks trace on from its end, double-click to finish", this::extendSelectedPath));
		row.add(actionButton(IconFactory.GLYPH.UNDO, SMALL_ICON_SCALE, "Undo the last segment (Z or Ctrl+Z)", this::undoLastSegment));
		row.add(actionButton(IconFactory.GLYPH.CHECK_DOUBLE, SMALL_ICON_SCALE, "Finish the path (Enter or double-click)", this::finishPath));
		row.add(actionButton(IconFactory.GLYPH.TRASH, SMALL_ICON_SCALE, "Discard the path in progress (Esc)", this::discardPath));
		row.addSeparator();
		status = new JProgressBar();
		status.setStringPainted(true);
		status.setString("");
		row.add(status);
		cancel = actionButton(IconFactory.GLYPH.CIRCLE_XMARK, SMALL_ICON_SCALE, "<html>Interactive tracing:<br>Cancel the current search", this::cancelSearch);
		cancel.setEnabled(false);
		row.add(cancel);
		return row;
	}

	private JToggleButton modeButton(final ButtonGroup group, final Mode m, final IconFactory.GLYPH glyph, final String tip) {
		final JToggleButton b = new JToggleButton();
		IconFactory.assignIcon(b, glyph, (Color) null, ICON_SCALE);
		b.setSelected(mode == m);
		b.setToolTipText(tip);
		b.setFocusable(false);
		b.addActionListener(e -> setMode(m));
		group.add(b);
		modeButtons.put(m, b);
		return b;
	}

	/** a flat toolbar button with a glyph icon */
	static JButton actionButton(final IconFactory.GLYPH glyph, final float scale, final String tip, final Runnable action) {
		final JButton b = new JButton();
		IconFactory.assignIcon(b, glyph, (Color) null, scale);
		b.setToolTipText(tip);
		b.setFocusable(false);
		b.addActionListener(e -> action.run());
		return b;
	}

	private void setMode(final Mode m) {
		if (m == Mode.NONE) discardPath();
		switchMode(m);
		showStatus(m == Mode.NONE ? "" : "Click to start a path");
	}

	/** changes the mode and selects its button, keeping the path in progress (for Space) */
	private void switchMode(final Mode m) {
		mode = m;
		if (m != Mode.NONE) lastTracingMode = m;
		final JToggleButton b = modeButtons.get(m);
		if (b != null && !b.isSelected()) b.setSelected(true);
	}

	void showStatus(final String msg) {
		if (status == null) return;
		SwingUtilities.invokeLater(() -> {
			status.setString(msg);
			status.setToolTipText(msg.isEmpty() ? null : msg); // the whole message, if the bar cuts it
		});
	}

	/** while SNT's search runs: a moving status bar and the cancel button */
	private void showBusy(final boolean busy) {
		if (status == null) return;
		SwingUtilities.invokeLater(() -> {
			status.setIndeterminate(busy);
			cancel.setEnabled(busy);
		});
	}

	private void cancelSearch() {
		final Future<?> s = search;
		if (s != null) s.cancel(true);
	}

	// ---- BVB hooks ----

	/** listens to clicks on BVB's canvas (again after BVB restarts, the canvas is new) */
	void attach(final BigVolumeBrowser bvb) {
		if (attachedTo != null) removeListeners(attachedTo);
		attachedTo = bvb;
		bvb.bvvViewer.getDisplay().getComponent().addMouseListener(this);
		bvb.bvvViewer.getDisplay().getComponent().addMouseMotionListener(this);
		menu.install(bvb.bvvViewer.getDisplay().getComponent());
		installKeys(bvb);
	}

	void detach() {
		discardPath();
		if (attachedTo != null) {
			attachedTo.getKeybindings().removeInputMap(KEYS_ID);
			attachedTo.getKeybindings().removeActionMap(KEYS_ID);
		}
		if (attachedTo != null && attachedTo.bvvViewer != null)
			removeListeners(attachedTo);
		attachedTo = null;
		progress = null;
	}

	private void removeListeners(final BigVolumeBrowser bvb) {
		if (bvb.bvvViewer == null) return;
		bvb.bvvViewer.getDisplay().getComponent().removeMouseListener(this);
		bvb.bvvViewer.getDisplay().getComponent().removeMouseMotionListener(this);
		menu.uninstall(bvb.bvvViewer.getDisplay().getComponent());
	}

	// ---- keys ----

	/**
	 * The keys of SNT's image canvas and BVV viewer: Z or Ctrl+Z (Cmd+Z on macOS) undo the last segment, Enter
	 * finishes the path and Esc discards it, Space toggles tracing with a tap or pauses it while held, and G selects
	 * the path nearest the cursor (Shift+G adds it, Alt+G deselects the last selected, Shift+Alt+G all). They go
	 * through BVB's key bindings, added after BVB's own, so they take over Ctrl+Z, BVB's rotation about the view's
	 * Z axis (the Transform card still rotates); Enter and Esc go on to BVB's own keys when no path is in progress
	 * (Esc ends BVB's manual transform). They do nothing while a text field has the focus.
	 */
	private void installKeys(final BigVolumeBrowser bvb) {
		bvb.getKeybindings().removeInputMap(KEYS_ID); // installed before (BVB restarted): see BVB's own keys only
		bvb.getKeybindings().removeActionMap(KEYS_ID);
		final InputMap keys = new InputMap();
		final ActionMap actions = new ActionMap();
		keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, 0), "snt-undo-segment");
		keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK), "snt-undo-segment");
		keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()),
				"snt-undo-segment");
		actions.put("snt-undo-segment", keyAction(() -> {
			if (isPathInProgress()) undoLastSegment();
		}));
		final KeyStroke enter = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0);
		keys.put(enter, "snt-finish-path");
		actions.put("snt-finish-path", keyAction(orBvbKey(bvb, enter, this::finishPath)));
		final KeyStroke esc = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
		keys.put(esc, "snt-discard-path");
		actions.put("snt-discard-path", keyAction(orBvbKey(bvb, esc, this::discardPath)));
		keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_G, 0), "snt-select-nearest");
		actions.put("snt-select-nearest", keyAction(() -> selectNearest(mousePoint, false)));
		keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_G, InputEvent.SHIFT_DOWN_MASK), "snt-add-nearest");
		actions.put("snt-add-nearest", keyAction(() -> selectNearest(mousePoint, true)));
		keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_G, InputEvent.ALT_DOWN_MASK), "snt-deselect-last");
		actions.put("snt-deselect-last", keyAction(() -> deselect(false)));
		keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_G, InputEvent.SHIFT_DOWN_MASK | InputEvent.ALT_DOWN_MASK), "snt-select-none");
		actions.put("snt-select-none", keyAction(() -> deselect(true)));
		keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, false), "snt-space-press");
		actions.put("snt-space-press", keyAction(this::spacePressed));
		keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, true), "snt-space-release");
		actions.put("snt-space-release", keyAction(this::spaceReleased));
		bvb.getKeybindings().addInputMap(KEYS_ID, keys);
		bvb.getKeybindings().addActionMap(KEYS_ID, actions);
	}

	/**
	 * runs the action while a path is in progress, otherwise what BVB binds to the same key (looked up now, before
	 * SNT's keys are added, and run with BVB's action of that moment)
	 */
	private Runnable orBvbKey(final BigVolumeBrowser bvb, final KeyStroke key, final Runnable action) {
		final Object bvbKey = bvb.getKeybindings().getConcatenatedInputMap().get(key);
		return () -> {
			if (isPathInProgress() || computing) {
				action.run();
				return;
			}
			final Action own = (bvbKey == null) ? null : bvb.getKeybindings().getConcatenatedActionMap().get(bvbKey);
			if (own != null && own.isEnabled())
				own.actionPerformed(new ActionEvent(bvb.bvvViewer.getDisplay().getComponent(), ActionEvent.ACTION_PERFORMED, null));
		};
	}

	private static Action keyAction(final Runnable r) {
		return new AbstractAction() {
			@Override
			public void actionPerformed(final ActionEvent e) {
				final AWTEvent key = EventQueue.getCurrentEvent(); // the key event (the action's source is the window)
				if ((key instanceof KeyEvent && ((KeyEvent) key).getComponent() instanceof JTextComponent)
						|| KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() instanceof JTextComponent)
					return; // typing in a field of BVB's cards
				r.run();
			}
		};
	}

	private void spacePressed() {
		if (spaceDown) return; // key repeat
		spaceDown = true;
		heldFrom = null;
		spaceTimer = new Timer(SPACE_HOLD_MS, e -> {
			spaceTimer = null;
			if (mode == Mode.NONE) return; // nothing to pause
			heldFrom = mode;
			switchMode(Mode.NONE);
			showStatus("Tracing paused: release Space to resume");
		});
		spaceTimer.setRepeats(false);
		spaceTimer.start();
	}

	private void spaceReleased() {
		if (!spaceDown) return;
		spaceDown = false;
		if (spaceTimer != null) { // a tap: toggles tracing, keeping the path in progress
			spaceTimer.stop();
			spaceTimer = null;
			switchMode(mode == Mode.NONE ? lastTracingMode : Mode.NONE);
			showStatus(mode == Mode.NONE ? "Tracing off: Space to turn it on" : resumeMessage());
			return;
		}
		if (heldFrom != null) { // the end of a hold
			switchMode(heldFrom);
			heldFrom = null;
			showStatus(resumeMessage());
		}
	}

	private String resumeMessage() {
		final String m = (mode == Mode.MANUAL) ? "Manual tracing" : "Interactive tracing";
		return m + (isPathInProgress() ? ": click to extend" : ": click to start a path");
	}

	/** BVB must not restart while a path is in progress (the transient skeleton would be lost) */
	String restartBlockReason() {
		return isPathInProgress() ? "A path is being traced in SNT (finish or discard it first)." : null;
	}

	boolean isPathInProgress() {
		return previousNode != null || tempPath != null;
	}

	/** manual or interactive tracing on */
	boolean isTracing() {
		return mode != Mode.NONE;
	}

	/** SNT's search is tracing a segment */
	boolean isComputing() {
		return computing;
	}

	/** the BVB the tracer listens to, or null */
	BigVolumeBrowser bvb() {
		return attachedTo;
	}

	// ---- clicks ----

	@Override
	public void mouseMoved(final MouseEvent e) {
		mousePoint = e.getPoint();
	}

	@Override
	public void mouseDragged(final MouseEvent e) {
		mousePoint = e.getPoint();
	}

	@Override
	public void mousePressed(final MouseEvent e) {
		mousePoint = e.getPoint();
		pressPoint = e.getPoint();
		pressAltDown = e.isAltDown();
		pressShiftDown = e.isShiftDown();
	}

	@Override
	public void mouseReleased(final MouseEvent e) {
		final Point start = pressPoint;
		pressPoint = null;
		if (start == null || !SwingUtilities.isLeftMouseButton(e)) return;
		if (start.distance(e.getPoint()) > CLICK_TOLERANCE_PX) return; // a drag: BVB rotates or pans
		if (mode == Mode.NONE) {
			selectAt(e.getPoint(), e.isShiftDown() || pressShiftDown);
			return;
		}
		if (isSntBusy()) return;
		if (e.getClickCount() >= 2) {
			finishByDoubleClick();
			return;
		}
		lastClick = null;
		if (computing) return; // a segment is still being traced
		traceAt(e.getPoint(), e.isAltDown() || pressAltDown);
	}

	/** A click that traces, and what became of it: a double-click takes back what its first click did. */
	private static final class TracingClick {
		/** whether the path had segments already (otherwise the click makes its first one, which a double-click keeps) */
		final boolean addsToSegments;
		/** taken back: what it finds or traces is not used */
		boolean dropped;
		/** its segment is part of the path */
		boolean traced;

		TracingClick(final boolean addsToSegments) {
			this.addsToSegments = addsToSegments;
		}
	}

	/**
	 * Finishes the path without a segment to the double-click itself, which its first click has started. A path
	 * without segments keeps it: a click and then a double-click make a path between the two points.
	 */
	private void finishByDoubleClick() {
		final TracingClick first = lastClick;
		lastClick = null;
		if (first != null && first.addsToSegments) {
			first.dropped = true;
			if (first.traced) removeLastSegment();
			else cancelSearch();
		}
		finishPath(); // once the click or the search running now is over
	}

	/**
	 * A tracing click at a canvas point: starts a path, or a branch if fork (Alt+click or the menu's "Fork"), or
	 * traces a segment to it.
	 */
	void traceAt(final Point at, final boolean fork) {
		final BigVolumeBrowser bvb = attachedTo;
		final boolean starts = previousNode == null;
		final boolean forkStart = fork && starts;
		final int frame = BvbFrameLoader.shownFrame(bvb);
		if (!starts && viewer.isTimeLapse() && frame != pathFrame) {
			showStatus("This path is on frame " + pathFrame + ": go back to it to continue");
			return;
		}
		// a click that continues a path lands on the structure nearest to its last node in depth, not on a brighter one
		// in front of or behind it
		final double[] near = starts ? null : new double[] { previousNode.x, previousNode.y, previousNode.z };
		final TracingClick click = new TracingClick(tempPath != null);
		final int path = pathCount;
		lastClick = click;
		computing = true;
		// picking reads pixels: off the Swing thread
		new SwingWorker<Object[], Void>() {
			@Override
			protected Object[] doInBackground() {
				if (starts) frames.load(frame, tracingSource());
				if (forkStart) {
					// a path finished a moment ago reaches BVB with the next sync
					viewer.awaitPathSync(SYNC_WAIT_MS);
					return new Object[] { null, bvb.pickSkeleton(at) };
				}
				return new Object[] { bvb.pickVolume(at, tracingSource(), near), null };
			}

			@Override
			protected void done() {
				computing = false;
				try {
					final Object[] r = get();
					if (click.dropped || path != pathCount) return; // taken back, or the path was discarded
					if (starts) pathFrame = frame;
					onClick((VolumePick) r[0], (SkeletonPick) r[1], fork, click);
				} catch (final Exception ex) {
					showStatus(messageOf(ex));
				} finally {
					finishIfPending();
				}
			}
		}.execute();
	}

	/** the message for the user of an exception on a background thread */
	private static String messageOf(final Exception ex) {
		final Throwable cause = (ex instanceof ExecutionException && ex.getCause() != null) ? ex.getCause() : ex;
		return (cause instanceof IllegalStateException) ? cause.getMessage() : "Click failed: " + cause;
	}

	/** SNT paused, tracing paused, loading or saving: clicks do nothing (as in SNT's other viewers) */
	boolean isSntBusy() {
		if (snt.getUI() == null) return false;
		final int state = snt.getUI().getState();
		return state == SNTUI.LOADING || state == SNTUI.SAVING || state == SNTUI.TRACING_PAUSED || state == SNTUI.SNT_PAUSED;
	}

	/** the BVB source of SNT's tracing channel, or null (then any visible volume) */
	BvvStackSource<?> tracingSource() {
		final List<BvvStackSource<?>> sources = viewer.getImageSources();
		final int c = snt.getChannel() - 1;
		return (c >= 0 && c < sources.size()) ? sources.get(c) : null;
	}

	private void onClick(final VolumePick vp, final SkeletonPick sp, final boolean fork, final TracingClick click) {
		if (previousNode == null && fork) {
			// the branch starts on its parent, at the fork point (not at the volume behind it, which in dense
			// data can be another structure far away in depth)
			if (!startFork(sp)) return;
			previousNode = new Path.PathNode(forkPoint.x, forkPoint.y, forkPoint.z);
			segmentSizes.clear();
			showProgress();
			showStatus("Branch started: click to extend");
			return;
		}
		if (vp == null) {
			showStatus("Missed the image");
			return;
		}
		final Path.PathNode node = new Path.PathNode(vp.world);
		if (previousNode == null) {
			previousNode = node;
			segmentSizes.clear();
			showProgress();
			showStatus("Click to extend, double-click to end");
			return;
		}
		traceSegment(previousNode, node, forkPoint, click);
	}

	/** an Alt+click on a path: the clicked point of the path becomes the fork point */
	private boolean startFork(final SkeletonPick sp) {
		final Path parent = (sp == null) ? null : snt.getPathAndFillManager().getPathFromID(sp.branchId);
		if (parent == null || sp.node < 0 || sp.node >= parent.size()) {
			showStatus("No path here to branch from");
			return false;
		}
		snt.selectPath(parent, false);
		forkPoint = forkPointOn(parent, sp);
		return true;
	}

	/** a click this close to a node (fraction of the segment) branches from the node itself */
	private static final double AT_NODE = 0.05;

	/**
	 * The point of {@code parent} under the click: a node if the click is at one, otherwise a node inserted into
	 * the parent there, so the branch starts where the click is even if the parent's nodes are far apart (as
	 * SNT's BVV viewer does). BVB's branch = the path, its nodes = the path's nodes, so the pick's segment is
	 * the path's.
	 */
	private PointInImage forkPointOn(final Path parent, final SkeletonPick sp) {
		final int seg = sp.segment;
		if (seg < 0 || seg + 1 >= parent.size()) return parent.getNode(sp.node); // a node sphere or the join
		final double t = sp.fraction;
		if (t <= AT_NODE) return parent.getNode(seg);
		if (t >= 1 - AT_NODE) return parent.getNode(seg + 1);
		final Path.PathNode a = parent.getNode(seg), b = parent.getNode(seg + 1);
		// insertNode keeps the parent's other branches on their nodes
		parent.insertNode(seg + 1, new PointInImage(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y), a.z + t * (b.z - a.z)));
		viewer.requestSync(); // BVB shows the parent with its new node
		return parent.getNode(seg + 1);
	}

	// ---- selecting paths (no tracing) ----

	/** a click on a path selects it; Shift+click adds it to the selection, or removes it if it is selected */
	private void selectAt(final Point at, final boolean shift) {
		final BigVolumeBrowser bvb = attachedTo;
		if (bvb == null || snt.getUI() == null) return;
		new SwingWorker<SkeletonPick, Void>() {
			@Override
			protected SkeletonPick doInBackground() {
				viewer.awaitPathSync(SYNC_WAIT_MS);
				return bvb.pickSkeleton(at);
			}

			@Override
			protected void done() {
				try {
					select(get(), shift);
				} catch (final Exception ex) {
					showStatus("Selection failed: " + ex.getMessage());
				}
			}
		}.execute();
	}

	private void select(final SkeletonPick sp, final boolean shift) {
		final Path clicked = (sp == null) ? null : snt.getPathAndFillManager().getPathFromID(sp.branchId);
		if (clicked == null) return; // beside the paths: the selection stays (the click may have ended a rotation)
		select(clicked, shift, true);
	}

	/** selects a path, or adds it to the selection; toggle: removes it instead if it is already selected */
	private void select(final Path clicked, final boolean add, final boolean toggle) {
		// the Path Manager lists the unfitted original of a fitted path (as SNT#selectPath does)
		final Path entry = snt.getPathAndFillManager().isDeFactoPath(clicked) ? clicked : clicked.getUnfitted();
		final Collection<Path> selected = snt.getSelectedPaths();
		if (add && toggle && selected.contains(entry)) {
			final Set<Path> remaining = new HashSet<>(selected);
			remaining.remove(entry);
			snt.getUI().getPathManager().setSelectedPaths(remaining, this);
			showStatus(entry.getName() + " deselected");
			return;
		}
		snt.selectPath(clicked, add);
		showStatus(entry.getName() + " selected");
	}

	/** G and Shift+G, as in SNT: selects the path nearest a canvas point on the screen, however far, or adds it */
	void selectNearest(final Point at, final boolean add) {
		final BigVolumeBrowser bvb = attachedTo;
		if (bvb == null || snt.getUI() == null) return;
		if (at == null) {
			showStatus("Move the mouse over the view first");
			return;
		}
		new SwingWorker<SkeletonPick, Void>() {
			@Override
			protected SkeletonPick doInBackground() {
				viewer.awaitPathSync(SYNC_WAIT_MS);
				return bvb.pickNearestSkeleton(at);
			}

			@Override
			protected void done() {
				try {
					final SkeletonPick sp = get();
					final Path nearest = (sp == null) ? null : snt.getPathAndFillManager().getPathFromID(sp.branchId);
					if (nearest == null) showStatus("No paths shown");
					else select(nearest, add, false);
				} catch (final Exception ex) {
					showStatus("Selection failed: " + ex.getMessage());
				}
			}
		}.execute();
	}

	/** Alt+G and Shift+Alt+G, as in SNT: deselects the path selected last, or all */
	void deselect(final boolean all) {
		if (snt.getUI() == null) return;
		if (all) {
			showStatus(snt.selectNone() ? "Selection cleared" : "Nothing selected");
			return;
		}
		final Path last = snt.deselectLastPath();
		showStatus(last == null ? "Nothing selected" : last.getName() + " deselected");
	}

	// ---- tracing ----

	/** traces to a click; the path goes on from there only if that worked (not cancelled, not out of bounds) */
	private void traceSegment(final Path.PathNode start, final Path.PathNode end, final PointInImage fork,
			final TracingClick click) {
		final int path = pathCount;
		computing = true;
		final boolean manual = mode == Mode.MANUAL;
		showStatus("Tracing...");
		if (!manual) showBusy(true);
		final SearchProgressCallback callback = new SearchProgressCallback() {
			@Override
			public void pointsInSearch(final SearchInterface source, final long inOpen, final long inClosed) {
				showStatus(String.format("Tracing... %,d nodes", inClosed));
			}

			@Override
			public void finished(final SearchInterface source, final boolean success) {
			}

			@Override
			public void threadStatus(final SearchInterface source, final int currentStatus) {
			}
		};
		new SwingWorker<Path, Void>() {
			@Override
			protected Path doInBackground() {
				return manual ? snt.manualTrace(start, end, fork) : snt.autoTrace(start, end, fork, callback, f -> search = f);
			}

			@Override
			protected void done() {
				computing = false;
				showBusy(false);
				final boolean cancelled = search != null && search.isCancelled();
				search = null;
				try {
					final Path segment = get();
					if (path != pathCount || click.dropped) return; // the path was discarded, or the click taken back
					if (segment == null) {
						showStatus(cancelled ? "Search cancelled: click again to go on" : "Could not trace (out of bounds?)");
						return;
					}
					addSegment(segment);
					previousNode = end;
					forkPoint = null;
					click.traced = true;
					showProgress();
					showStatus("Click to extend, double-click to end");
				} catch (final Exception ex) {
					showStatus("Tracing failed: " + ex.getMessage());
				} finally {
					finishIfPending();
				}
			}
		}.execute();
	}

	private void addSegment(final Path segment) {
		if (tempPath == null) {
			tempPath = segment;
			segmentSizes.push(segment.size());
			return;
		}
		final int before = tempPath.size();
		tempPath.add(segment);
		segmentSizes.push(tempPath.size() - before);
	}

	/** takes the last segment off a path that has several */
	private void removeLastSegment() {
		final int n = segmentSizes.pop();
		for (int i = 0; i < n; i++) tempPath.removeNode(tempPath.size() - 1);
		if (tempPath.size() > 0) previousNode = new Path.PathNode(tempPath.lastNode());
	}

	/** a finish asked for while a click was being traced */
	private void finishIfPending() {
		if (!pendingFinish || computing) return;
		pendingFinish = false;
		finishPath();
	}

	/** adds the path in progress to the Path Manager (one click only: a single-point soma) */
	void finishPath() {
		if (computing) {
			pendingFinish = true;
			return;
		}
		if (!isPathInProgress()) return;
		if (extending != null) {
			finishExtending();
			return;
		}
		final Path path = (tempPath != null) ? tempPath : onePointPath(previousNode);
		// SNT's frame can have changed since the path was started (e.g. with the slider of a linked BDV viewer)
		if (viewer.isTimeLapse()) path.setCTposition(snt.getChannel(), pathFrame);
		if (path.size() == 1) path.setSWCType(Path.SWC_SOMA);
		path.setCanvasOffset(snt.getActiveCanvasPixelOffset());
		clear();
		snt.getPathAndFillManager().addPath(path);
		snt.updateAllViewers();
		showStatus("Path added to SNT");
	}

	// ---- continue extending a finished path ----

	/**
	 * Continues the path selected in SNT: the next clicks trace on from its last node (as "Continue Extending" in
	 * SNT's image canvas), and finishing appends what was traced to it. Until then the path is left as it is, so
	 * undo and discard do not touch it.
	 */
	void extendSelectedPath() {
		if (mode == Mode.NONE) {
			showStatus("Choose manual or interactive tracing first");
			return;
		}
		if (isPathInProgress() || computing) {
			showStatus("Finish or discard the current path first");
			return;
		}
		final Path base = snt.getSingleSelectedPath();
		if (base == null || base.size() == 0) {
			showStatus("Select one path to extend");
			return;
		}
		if (viewer.isTimeLapse()) extendOnFrame(base, base.getFrame());
		else startExtending(base);
	}

	/** shows the frame of a path in BVB, has SNT trace on it, and starts extending the path */
	private void extendOnFrame(final Path base, final int frame) {
		final int path = pathCount;
		computing = true;
		viewer.setBVBTimepoint(frame - 1);
		new SwingWorker<Void, Void>() {
			@Override
			protected Void doInBackground() {
				frames.load(frame, tracingSource());
				return null;
			}

			@Override
			protected void done() {
				computing = false;
				pendingFinish = false;
				try {
					get();
					if (path != pathCount) return;
					pathFrame = frame;
					startExtending(base);
				} catch (final Exception ex) {
					showStatus(messageOf(ex));
				}
			}
		}.execute();
	}

	private void startExtending(final Path base) {
		extending = base;
		previousNode = new Path.PathNode(base.lastNode());
		forkPoint = null;
		segmentSizes.clear();
		showProgress();
		showStatus("Extending " + base.getName() + ": click to add");
	}

	/** appends the traced segments to the path being extended */
	private void finishExtending() {
		final Path base = extending;
		final Path added = tempPath;
		clear();
		if (added == null || added.size() < 2) {
			showStatus("Nothing added to " + base.getName());
			return;
		}
		base.add(added); // skips the first node, which is the base's last one
		snt.getPathAndFillManager().resetListeners(base);
		snt.selectPath(base, false);
		snt.updateAllViewers();
		showStatus(base.getName() + " extended");
	}

	void undoLastSegment() {
		if (computing) {
			showStatus("Still tracing, please wait");
			return;
		}
		if (segmentSizes.isEmpty() || tempPath == null) {
			discardPath();
			return;
		}
		lastClick = null;
		removeLastSegment();
		if (tempPath.size() == 0 && extending != null) { // back at the end of the path being extended
			tempPath = null;
			previousNode = new Path.PathNode(extending.lastNode());
			showProgress();
			showStatus("Segment undone");
			return;
		}
		if (tempPath.size() == 0) {
			discardPath();
			return;
		}
		forkPoint = null;
		showProgress();
		showStatus("Segment undone");
	}

	void discardPath() {
		final boolean had = isPathInProgress();
		cancelSearch();
		clear();
		if (had) showStatus("Path discarded");
	}

	private void clear() {
		pathCount++;
		lastClick = null;
		extending = null;
		tempPath = null;
		previousNode = null;
		forkPoint = null;
		pendingFinish = false;
		segmentSizes.clear();
		showProgress();
	}

	private Path onePointPath(final Path.PathNode node) {
		final Calibration cal = snt.getCalibration();
		final Path p = new Path(cal.pixelWidth, cal.pixelHeight, cal.pixelDepth, cal.getUnit());
		p.addNode(node);
		return p;
	}

	/** the path in progress (or the first click) as a transient skeleton in BVB */
	private void showProgress() {
		final BigVolumeBrowser bvb = attachedTo;
		if (bvb == null) return;
		final Path shown = (tempPath != null) ? tempPath : (previousNode != null ? onePointPath(previousNode) : null);
		if (shown == null) {
			if (progress != null) bvb.removeSkeleton(progress);
			progress = null;
			return;
		}
		SkeletonData data = Bvb.toSkeletonData(Collections.singletonList(shown));
		final java.util.Map<Integer, int[]> colors = new java.util.HashMap<>();
		for (final SkeletonData.Branch br : data.branches()) colors.put(br.getId(), new int[] { PROGRESS_ARGB });
		data = data.withBranchColors(colors);
		if (progress == null) {
			progress = bvb.addTransientSkeleton(data);
			// a thin tube of fixed radius: traced segments have no radii, and BVB's automatic radius (half the node
			// spacing) makes a long manual segment a fat tube
			progress.setUseRadii(false);
			progress.setDefaultRadius(progressRadius());
		}
		else bvb.replaceSkeleton(progress, data);
	}

	/** radius of the path in progress: one voxel (the smallest voxel size) */
	private double progressRadius() {
		final Calibration cal = snt.getCalibration();
		final double r = Math.min(cal.pixelWidth, Math.min(cal.pixelHeight, cal.pixelDepth));
		return (r > 0 && Double.isFinite(r)) ? r : 1;
	}
}
