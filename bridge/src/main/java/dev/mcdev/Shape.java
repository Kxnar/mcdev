package dev.mcdev;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.util.Textifier;
import org.objectweb.asm.util.TraceMethodVisitor;

/** Fits a class that was compiled again to the one the game runs, and says what is different. */
final class Shape {
	/** Gives new static fields their values. It exists only in the running class. */
	static final String INITIALISER = "mcdev$initialise";

	/** What to run from now on, and what of it only a Java that can change the shape of a class accepts. */
	record Change(byte[] bytes, byte[] initialising, List<String> methods, List<String> shape, List<String> stays, List<String> impossible) {
		boolean nothing() {
			return this.methods.isEmpty() && this.shape.isEmpty() && this.stays.isEmpty() && this.impossible.isEmpty();
		}

		/** What the virtual machine gets. */
		byte[] running() {
			return this.initialising == null ? this.bytes : this.initialising;
		}
	}

	private final ClassNode before, after;
	private final String type;
	private final boolean flexible, mixin;
	private boolean rewritten;
	private final List<String> methods = new ArrayList<>(), shape = new ArrayList<>(), stays = new ArrayList<>(), impossible = new ArrayList<>();
	private final Map<String, FieldNode> addedStatics = new LinkedHashMap<>();

	private Shape(byte[] before, byte[] after, boolean flexible) {
		this.before = read(before);
		this.after = read(after);
		this.type = this.after.name.replace('/', '.');
		this.flexible = flexible;
		this.mixin = isMixin(this.after);
	}

	static ClassNode read(byte[] bytes) {
		ClassNode node = new ClassNode();
		new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
		return node;
	}

	static boolean isMixin(ClassNode node) {
		return annotated(node.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;");
	}

	private static boolean annotated(List<AnnotationNode> annotations, String type) {
		return annotations != null && annotations.stream().anyMatch(annotation -> annotation.desc.equals(type));
	}

	private static byte[] write(ClassNode node) {
		ClassWriter writer = new ClassWriter(0);
		node.accept(writer);
		return writer.toByteArray();
	}

	static Change between(byte[] before, byte[] after, boolean flexible) {
		return new Shape(before, after, flexible).change(after);
	}

	private Change change(byte[] compiled) {
		this.keepLambdaNames();
		this.compareClass();
		this.compareFields();
		MethodNode initialiser = this.addedStatics.isEmpty() ? null : this.initialiser();
		this.compareMethods();
		byte[] bytes = this.rewritten ? write(this.after) : compiled;
		byte[] initialising = null;
		if (initialiser != null) {
			this.after.methods.add(initialiser);
			initialising = write(this.after);
		}
		return new Change(bytes, initialising, this.methods, this.shape, this.stays, this.impossible);
	}

	// Differences.

	private void compareClass() {
		boolean parent = !this.before.superName.equals(this.after.superName), hierarchy = parent || !this.before.interfaces.equals(this.after.interfaces);
		if (!hierarchy && this.before.access == this.after.access) return;
		String change = this.type + " has other supertypes or modifiers";
		// Anonymous classes are numbered, so this is probably another one that took over the name.
		// And with another superclass, objects could sit in fields they no longer fit.
		if (parent || hierarchy && this.type.matches(".*\\$\\d+")) {
			this.impossible.add(change);
			return;
		}
		this.shape.add(change);
		if (!this.flexible || this.mixin) return;
		for (String type : this.before.interfaces) {
			// See NewMixins.guard.
			if (!this.after.interfaces.contains(type)) this.stays.add(this.type + " still counts as a " + type.replace('/', '.') + " until a restart");
		}
	}

	private void compareFields() {
		Map<String, FieldNode> fields = new HashMap<>();
		for (FieldNode field : this.before.fields) fields.put(field.name + field.desc, field);
		for (FieldNode field : this.after.fields) {
			String name = this.type + "." + field.name;
			FieldNode old = fields.remove(field.name + field.desc);
			boolean isStatic = (field.access & Opcodes.ACC_STATIC) != 0;
			if (old != null && isStatic && old.access == (field.access & ~Opcodes.ACC_FINAL) && old.access != field.access) {
				// Added earlier, and made settable then.
				field.access = old.access;
				this.rewritten = true;
			}
			if (old != null && old.access == field.access) {
				if (field.value != null && !field.value.equals(old.value)) this.stays.add(name + " is a constant, classes that were not compiled again keep the old value");
				continue;
			}
			if (old != null && ((old.access ^ field.access) & Opcodes.ACC_STATIC) == 0) {
				this.shape.add("field " + name + " has other modifiers");
				continue;
			}
			this.shape.add("field " + name + " is new or has another type");
			if (!this.flexible || annotated(field.visibleAnnotations, "Lorg/spongepowered/asm/mixin/Shadow;")) continue;
			if ((field.access & Opcodes.ACC_ENUM) != 0) {
				this.impossible.add(name + " is a new enum constant");
			} else if (!isStatic) {
				this.stays.add(name + " is 0, false or null in objects that already existed");
			} else if (this.mixin || (this.after.access & Opcodes.ACC_INTERFACE) != 0) {
				if (field.value == null) this.stays.add(name + " is 0, false or null, because the static initialiser does not run again");
			} else {
				// Only a static initialiser may set a final field, and that one has already run.
				if ((field.access & Opcodes.ACC_FINAL) != 0) {
					field.access &= ~Opcodes.ACC_FINAL;
					this.rewritten = true;
				}
				this.addedStatics.put(field.name + field.desc, field);
			}
		}
		fields.values().forEach(field -> this.shape.add("field " + this.type + "." + field.name + " is gone or has another type"));
	}

	private void compareMethods() {
		Map<String, MethodNode> old = new HashMap<>();
		for (MethodNode method : this.before.methods) old.put(method.name + method.desc + method.access, method);
		for (MethodNode method : this.after.methods) {
			MethodNode previous = old.remove(method.name + method.desc + method.access);
			if (method.name.equals("<clinit>")) {
				if (!text(method).equals(previous == null ? null : text(previous))) this.compareInitialiser(method, previous);
			} else if (previous == null) {
				this.shape.add(this.describe(method) + " is new or has another signature");
			} else if (!text(previous).equals(text(method))) {
				this.methods.add(method.name + method.desc);
			}
		}
		old.values().stream().filter(method -> !method.name.equals("<clinit>")).forEach(method -> this.shape.add(this.describe(method) + " is gone or has another signature"));
	}

	/** Whether the static initialiser does anything new besides setting the fields that got their values another way. */
	private void compareInitialiser(MethodNode method, MethodNode previous) {
		if (!this.flexible && previous == null) {
			this.shape.add("the static initialiser of " + this.type + " is new");
			return;
		}
		MethodNode rest = copy(method);
		for (int[] slice : this.slices.values()) {
			for (int i = slice[0]; i <= slice[1]; i++) {
				AbstractInsnNode old = method.instructions.get(i);
				if (old instanceof LabelNode || old instanceof LineNumberNode || old instanceof FrameNode) continue;
				rest.instructions.set(rest.instructions.get(i), new InsnNode(Opcodes.NOP));
			}
		}
		if (statements(rest).equals(previous == null ? statements(null) : statements(previous))) return;
		this.stays.add("the static initialiser of " + this.type + " does not run again");
	}

	private static String statements(MethodNode method) {
		if (method == null) return "RETURN";
		return text(method).lines().map(String::strip).filter(line -> !line.isEmpty() && !line.equals("NOP") && !line.startsWith("MAX") && !line.matches("L\\d+")).collect(java.util.stream.Collectors.joining("\n"));
	}

	private static MethodNode copy(MethodNode method) {
		MethodNode copy = new MethodNode(Opcodes.ASM9, method.access, method.name, method.desc, method.signature, null);
		method.accept(copy);
		return copy;
	}

	/** The code itself: no line numbers, names of variables or frames, which change with every edit above. */
	private static String text(MethodNode method) {
		Textifier text = new Textifier();
		MethodNode copy = copy(method);
		for (AbstractInsnNode node : copy.instructions.toArray()) {
			if (node instanceof LineNumberNode || node instanceof FrameNode) copy.instructions.remove(node);
		}
		copy.localVariables = null;
		// Labels nobody jumps to only marked lines.
		Set<LabelNode> used = targets(copy);
		for (AbstractInsnNode node : copy.instructions.toArray()) {
			if (node instanceof LabelNode label && !used.contains(label)) copy.instructions.remove(node);
		}
		copy.accept(new TraceMethodVisitor(text));
		StringWriter out = new StringWriter();
		text.print(new PrintWriter(out, true));
		return out.toString();
	}

	private static Set<LabelNode> targets(MethodNode method) {
		Set<LabelNode> used = new HashSet<>();
		for (AbstractInsnNode node : method.instructions) used.addAll(jumps(node));
		for (TryCatchBlockNode block : method.tryCatchBlocks) used.addAll(List.of(block.start, block.end, block.handler));
		return used;
	}

	private static List<LabelNode> jumps(AbstractInsnNode node) {
		if (node instanceof JumpInsnNode jump) return List.of(jump.label);
		List<LabelNode> all = new ArrayList<>();
		if (node instanceof TableSwitchInsnNode table) {
			all.addAll(table.labels);
			all.add(table.dflt);
		} else if (node instanceof LookupSwitchInsnNode lookup) {
			all.addAll(lookup.labels);
			all.add(lookup.dflt);
		}
		return all;
	}

	private String describe(MethodNode method) {
		return (isLambda(method.name) ? "the lambda " : "method ") + this.type + "." + method.name;
	}

	// Lambdas.

	/** javac writes lambda$init$0, Kotlin init$lambda$0. */
	private static boolean isLambda(String name) {
		return name.contains("lambda$");
	}

	/**
	 * Compilers number lambdas, so one more shifts all that follow. Those the game already holds, such as event
	 * listeners, find their code by that name. Each keeps the name it had.
	 */
	private void keepLambdaNames() {
		List<MethodNode> old = lambdas(this.before), fresh = lambdas(this.after);
		if (old.isEmpty() || fresh.isEmpty()) return;
		Map<String, String> names = new HashMap<>();
		// The same code, the same place, and then whatever is left in the same method.
		match(old, fresh, names, (a, b) -> a.name.equals(b.name) && body(a).equals(body(b)));
		match(old, fresh, names, (a, b) -> body(a).equals(body(b)));
		match(old, fresh, names, (a, b) -> family(a.name).equals(family(b.name)));
		Set<String> taken = new HashSet<>();
		this.before.methods.forEach(method -> taken.add(method.name));
		this.after.methods.forEach(method -> taken.add(method.name));
		for (MethodNode method : fresh) {
			// New ones must not take the name of one that is gone but may still be held.
			String name = method.name;
			for (int i = 1; this.before.methods.stream().anyMatch(is(name)) || i > 1 && taken.contains(name); i++) name = method.name + "$" + i;
			taken.add(name);
			names.put(method.name, name);
		}
		names.entrySet().removeIf(entry -> entry.getKey().equals(entry.getValue()));
		if (names.isEmpty()) return;
		this.rewritten = true;
		for (MethodNode method : this.after.methods) {
			if (names.containsKey(method.name)) method.name = names.get(method.name);
			for (AbstractInsnNode node : method.instructions) {
				if (node instanceof MethodInsnNode call && call.owner.equals(this.after.name)) call.name = names.getOrDefault(call.name, call.name);
				if (!(node instanceof InvokeDynamicInsnNode dynamic)) continue;
				for (int i = 0; i < dynamic.bsmArgs.length; i++) {
					if (dynamic.bsmArgs[i] instanceof Handle handle && handle.getOwner().equals(this.after.name) && names.containsKey(handle.getName())) {
						dynamic.bsmArgs[i] = new Handle(handle.getTag(), handle.getOwner(), names.get(handle.getName()), handle.getDesc(), handle.isInterface());
					}
				}
			}
		}
	}

	private static java.util.function.Predicate<MethodNode> is(String name) {
		return method -> method.name.equals(name);
	}

	private static List<MethodNode> lambdas(ClassNode node) {
		List<MethodNode> out = new ArrayList<>();
		for (MethodNode method : node.methods) if (isLambda(method.name)) out.add(method);
		return out;
	}

	private static void match(List<MethodNode> old, List<MethodNode> fresh, Map<String, String> names, java.util.function.BiPredicate<MethodNode, MethodNode> same) {
		fresh.removeIf(method -> {
			for (MethodNode candidate : old) {
				if (!candidate.desc.equals(method.desc) || candidate.access != method.access || !same.test(candidate, method)) continue;
				old.remove(candidate);
				names.put(method.name, candidate.name);
				return true;
			}
			return false;
		});
	}

	private static String body(MethodNode method) {
		return text(method).replaceAll("[\\w$]*lambda\\$[\\w$]*", "lambda");
	}

	private static String family(String name) {
		return name.replaceAll("(\\$\\d+)+$", "");
	}

	// New static fields.

	/** Where in the static initialiser each new field gets its value: the first and last instruction. */
	private final Map<String, int[]> slices = new LinkedHashMap<>();

	private MethodNode initialiser() {
		MethodNode out = new MethodNode(Opcodes.ASM9, Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, INITIALISER, "()V", null, null);
		MethodNode source = this.after.methods.stream().filter(is("<clinit>")).findFirst().orElse(null);
		Set<String> set = new HashSet<>();
		if (source != null) this.slice(source, set);
		int done = -1;
		for (int[] slice : this.slices.values()) {
			// One statement can set two fields.
			if (slice[1] <= done) continue;
			append(source, slice[0], slice[1], out);
			done = slice[1];
		}
		for (Map.Entry<String, FieldNode> added : this.addedStatics.entrySet()) {
			FieldNode field = added.getValue();
			if (field.value != null) {
				out.instructions.add(new LdcInsnNode(field.value));
				out.instructions.add(new FieldInsnNode(Opcodes.PUTSTATIC, this.after.name, field.name, field.desc));
			} else if (set.contains(added.getKey()) && !this.slices.containsKey(added.getKey())) {
				this.stays.add(this.type + "." + field.name + " is 0, false or null, because a static block sets it and that does not run again");
			}
		}
		if (out.instructions.size() == 0) return null;
		out.instructions.add(new InsnNode(Opcodes.RETURN));
		out.maxStack = Math.max(2, source == null ? 0 : source.maxStack);
		out.maxLocals = source == null ? 0 : source.maxLocals;
		return out;
	}

	private void slice(MethodNode source, Set<String> set) {
		Frame<BasicValue>[] frames;
		try {
			frames = new Analyzer<>(new BasicInterpreter()).analyze(this.after.name, source);
		} catch (AnalyzerException e) {
			return;
		}
		for (int end = 0; end < source.instructions.size(); end++) {
			if (!(source.instructions.get(end) instanceof FieldInsnNode put) || put.getOpcode() != Opcodes.PUTSTATIC || !put.owner.equals(this.after.name)) continue;
			String key = put.name + put.desc;
			if (!this.addedStatics.containsKey(key)) continue;
			set.add(key);
			// Backwards to where nothing is on the stack and no jump leads in or out.
			boolean found = false;
			for (int start = end; start >= 0; start--) {
				// The statement before.
				if (found && source.instructions.get(start) instanceof FieldInsnNode other && other.getOpcode() == Opcodes.PUTSTATIC && other.owner.equals(this.after.name)) break;
				if (frames[start] == null || frames[start].getStackSize() != 0 || !closed(source, start, end)) continue;
				found = true;
				if (this.independent(source, start, end)) this.slices.put(key, new int[] {start, end});
				// Kotlin makes lists in a variable first. In Java a variable means a static block, which may do other things too.
				else if (annotated(this.after.visibleAnnotations, "Lkotlin/Metadata;")) continue;
				break;
			}
		}
	}

	private static boolean closed(MethodNode source, int start, int end) {
		for (int i = 0; i < source.instructions.size(); i++) {
			boolean inside = i >= start && i <= end;
			for (LabelNode label : jumps(source.instructions.get(i))) {
				int target = source.instructions.indexOf(label);
				if (inside ? target < start || target > end : target > start && target <= end) return false;
			}
		}
		for (TryCatchBlockNode block : source.tryCatchBlocks) {
			if (source.instructions.indexOf(block.start) <= end && source.instructions.indexOf(block.end) > start) return false;
		}
		return true;
	}

	/** Uses no variable from before, and sets nothing that already has a value. */
	private boolean independent(MethodNode source, int start, int end) {
		Set<Integer> own = new HashSet<>();
		for (int i = start; i <= end; i++) {
			AbstractInsnNode node = source.instructions.get(i);
			if (node instanceof VarInsnNode variable) {
				if (variable.getOpcode() >= Opcodes.ISTORE && variable.getOpcode() <= Opcodes.ASTORE) own.add(variable.var);
				else if (!own.contains(variable.var)) return false;
			}
			if (node instanceof IincInsnNode increment && !own.contains(increment.var)) return false;
			if (node instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTSTATIC && put.owner.equals(this.after.name) && !this.addedStatics.containsKey(put.name + put.desc)) return false;
		}
		return true;
	}

	private static void append(MethodNode source, int start, int end, MethodNode out) {
		Map<LabelNode, LabelNode> labels = new HashMap<>();
		Set<Integer> own = new HashSet<>();
		for (AbstractInsnNode node : source.instructions) {
			if (node instanceof LabelNode label) labels.put(label, new LabelNode());
		}
		for (int i = start; i <= end; i++) {
			AbstractInsnNode node = source.instructions.get(i);
			if (node instanceof VarInsnNode variable) own.add(variable.var);
			AbstractInsnNode copy = node.clone(labels);
			if (copy instanceof FrameNode frame) frame.local = known(frame.local, own);
			out.instructions.add(copy);
		}
	}

	/** Variables of the statements before do not exist here. */
	private static List<Object> known(List<Object> locals, Set<Integer> own) {
		List<Object> out = new ArrayList<>();
		int slot = 0;
		for (Object local : locals == null ? List.of() : locals) {
			boolean wide = local == Opcodes.LONG || local == Opcodes.DOUBLE;
			if (own.contains(slot)) {
				out.add(local);
			} else {
				out.add(Opcodes.TOP);
				if (wide) out.add(Opcodes.TOP);
			}
			slot += wide ? 2 : 1;
		}
		return out;
	}
}
