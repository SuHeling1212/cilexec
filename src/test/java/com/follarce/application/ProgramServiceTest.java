package com.follarce.application;

import com.follarce.domain.port.AuditRepository;
import com.follarce.domain.port.AuthRepository;
import com.follarce.domain.port.EffectRepository;
import com.follarce.domain.port.EnvironmentRepository;
import com.follarce.domain.port.IpcRepository;
import com.follarce.domain.port.Isolation;
import com.follarce.domain.port.PackageRepository;
import com.follarce.domain.port.ProcessRepository;
import com.follarce.domain.port.ProgramRepository;
import com.follarce.domain.port.SchedulerRepository;
import com.follarce.domain.port.TerminalRepository;
import com.follarce.domain.port.TimerRepository;
import com.follarce.domain.port.TransactionContext;
import com.follarce.domain.port.TransactionExecutor;
import com.follarce.domain.port.TransactionWork;
import com.follarce.domain.port.VfsRepository;
import com.follarce.domain.audit.AuditEvent;
import com.follarce.domain.auth.Capability;
import com.follarce.domain.auth.UserAccount;
import com.follarce.domain.effect.EffectAttempt;
import com.follarce.domain.effect.EffectRequest;
import com.follarce.domain.ipc.IpcChannel;
import com.follarce.domain.ipc.IpcDelivery;
import com.follarce.domain.ipc.IpcMessage;
import com.follarce.domain.ipc.IpcSubscription;
import com.follarce.domain.ipc.IpcTopic;
import com.follarce.domain.packageinfo.PackageIndex;
import com.follarce.domain.packageinfo.PackageRelease;
import com.follarce.domain.packageinfo.ProcessPackageBinding;
import com.follarce.domain.process.CilProcess;
import com.follarce.domain.program.Program;
import com.follarce.domain.scheduler.SchedulerClaim;
import com.follarce.domain.scheduler.SchedulerQueueEntry;
import com.follarce.domain.terminal.TerminalSession;
import com.follarce.domain.timer.ProcessTimer;
import com.follarce.domain.vfs.ObjectHash;
import com.follarce.domain.vfs.FileRevision;
import com.follarce.domain.vfs.StoredObject;
import com.follarce.domain.vfs.VfsMount;
import com.follarce.domain.vfs.VfsNode;
import com.follarce.fcl.FclCompiler;
import com.follarce.fcl.FclProgramCodec;
import com.follarce.persistence.postgres.transaction.UserTransactionExecutor;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProgramServiceTest {
    private static final Instant NOW = Instant.parse("2026-07-22T03:00:00Z");

    @Test
    void recompilesIdenticalSourceStoredUnderTheLegacyNumericLanguage() {
        TestPersistence persistence = new TestPersistence();
        var service = new ProgramService(persistence, new FclCompiler(), new FclProgramCodec(),
                Clock.fixed(NOW, ZoneOffset.UTC), UUID::randomUUID);
        UUID owner = UUID.randomUUID();
        String source = "answer = 0.1 + 0.2 == 0.3";
        Program current = service.create(owner, source);
        Program legacy = new Program(current.programId(), current.programHash(), "fcl-0.0.5",
                current.runtimeFormatVersion(), current.sourceObjectHash(), current.compiledObjectHash(),
                current.statementCount(), current.createdAt());
        persistence.programs.byId.put(legacy.programId(), legacy);
        persistence.programs.byHash.put(legacy.programHash(), legacy);
        Program recompiled = service.create(owner, source);
        assertFalse(legacy.programId().equals(recompiled.programId()));
        assertEquals(ProgramService.LANGUAGE_VERSION, recompiled.languageVersion());
        assertTrue(ProgramService.compatiblePackageLanguage(legacy.languageVersion(), recompiled.languageVersion()));
    }

    @Test
    void currentProgramsAcceptOnlyTheCurrentPackageLanguage() {
        assertTrue(ProgramService.compatiblePackageLanguage(
                ProgramService.LANGUAGE_VERSION, ProgramService.LANGUAGE_VERSION));
        // 0.0.5 removed the legacy entity-function API, so pre-0.0.5 packages are not
        // import-compatible even when their package database could be read.
        assertFalse(ProgramService.compatiblePackageLanguage(
                "fcl-0.0.1", ProgramService.LANGUAGE_VERSION));
        assertFalse(ProgramService.compatiblePackageLanguage(
                "fcl-0.0.2", ProgramService.LANGUAGE_VERSION));
        assertFalse(ProgramService.compatiblePackageLanguage(
                "fcl-0.0.3", ProgramService.LANGUAGE_VERSION));
    }

    @Test
    void storesCanonicalSourceCompiledObjectAndProgramInOneUserTransaction() {
        TestPersistence persistence = new TestPersistence();
        UUID ownerId = UUID.randomUUID();
        UUID programId = UUID.randomUUID();
        ProgramService service = new ProgramService(persistence, new FclCompiler(),
                new FclProgramCodec(), Clock.fixed(NOW, ZoneOffset.UTC), () -> programId);
        String source = "first = 1\nsecond = first + 1\n";

        Program program = service.create(ownerId, source);

        assertEquals(1, persistence.userTransactions);
        assertEquals(ownerId, persistence.lastUser);
        assertEquals(Isolation.READ_COMMITTED, persistence.lastIsolation);
        assertEquals(programId, program.programId());
        assertEquals(ProgramService.LANGUAGE_VERSION, program.languageVersion());
        assertEquals(program.programHash(), program.sourceObjectHash());
        assertEquals(2, program.statementCount());
        assertEquals(NOW, program.createdAt());
        assertEquals(2, persistence.vfs.objects.size());

        StoredObject sourceObject = persistence.vfs.objects.get(program.sourceObjectHash());
        assertArrayEquals(source.getBytes(StandardCharsets.UTF_8),
                sourceObject.content().bytes());
        assertEquals(ProgramService.SOURCE_MEDIA_TYPE, sourceObject.mediaType());

        StoredObject compiledObject = persistence.vfs.objects.get(
                program.compiledObjectHash().orElseThrow());
        assertEquals(ProgramService.COMPILED_MEDIA_TYPE, compiledObject.mediaType());
        byte[] compiledBytes = compiledObject.content().bytes();
        assertArrayEquals(new byte[]{'F', 'C', 'L', 'B'}, java.util.Arrays.copyOf(compiledBytes, 4));
        assertEquals(program.programHash().value(), new FclProgramCodec().fromBytes(compiledBytes,
                program.runtimeFormatVersion(), source).sourceHash());
    }

    @Test
    void returnsExistingOwnerProgramForIdenticalLogicalContent() {
        TestPersistence persistence = new TestPersistence();
        UUID ownerId = UUID.randomUUID();
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        UUID[] identifiers = {firstId, secondId};
        int[] index = {0};
        ProgramService service = new ProgramService(persistence, new FclCompiler(),
                new FclProgramCodec(), Clock.fixed(NOW, ZoneOffset.UTC),
                () -> identifiers[index[0]++]);

        Program first = service.create(ownerId, "value = 42\n");
        Program duplicate = service.create(ownerId, "value = 42\n");

        assertSame(first, duplicate);
        assertEquals(firstId, duplicate.programId());
        assertEquals(2, persistence.userTransactions);
        assertEquals(1, persistence.programs.byId.size());
        assertEquals(2, persistence.vfs.objects.size());
    }

    @Test
    void findsAnExistingSourceIdentityBeforeInvokingTheCompiler() {
        TestPersistence persistence = new TestPersistence();
        UUID ownerId = UUID.randomUUID();
        String source = "@"; // This would fail to compile if the lookup happened too late.
        StoredObject sourceObject = StoredObject.create(
                new com.follarce.domain.vfs.BinaryContent(source.getBytes(StandardCharsets.UTF_8)),
                ProgramService.SOURCE_MEDIA_TYPE, NOW);
        Program existing = new Program(UUID.randomUUID(), sourceObject.objectHash(),
                ProgramService.LANGUAGE_VERSION, FclProgramCodec.FORMAT_VERSION,
                sourceObject.objectHash(), Optional.empty(), 0, NOW);
        persistence.programs.saveIfAbsent(existing);

        Program result = new ProgramService(persistence).create(ownerId, source);

        assertSame(existing, result);
        assertTrue(persistence.vfs.objects.isEmpty());
    }

    @Test
    void expandsVfsFilesAtTheIncludeLocationBeforePersistingAndCompiling() {
        TestPersistence persistence = new TestPersistence();
        UUID ownerId = UUID.randomUUID();
        VfsNode root = directory(ownerId, Optional.empty(), "/");
        VfsNode library = directory(ownerId, Optional.of(root.nodeId()), "lib");
        StoredObject source = StoredObject.create(new com.follarce.domain.vfs.BinaryContent(
                "func twice(value) { return value * 2 }\n".getBytes(StandardCharsets.UTF_8)),
                "text/x-fcl; charset=utf-8", NOW);
        VfsNode file = new VfsNode(UUID.randomUUID(), Optional.of(library.nodeId()), ownerId,
                "math.fcl", VfsNode.Type.FILE, Optional.of(source.objectHash()), Set.of(),
                false, NOW, NOW);
        persistence.vfs.saveObject(source);
        persistence.vfs.insertNode(root);
        persistence.vfs.insertNode(library);
        persistence.vfs.insertNode(file);

        Program program = new ProgramService(persistence).create(ownerId,
                "before = 1\ninclude \"lib/math.fcl\"\nafter = twice(before)\n", "/");
        String persisted = new String(persistence.vfs.objects.get(program.sourceObjectHash())
                .content().bytes(), StandardCharsets.UTF_8);

        assertFalse(persisted.contains("include"));
        assertTrue(persisted.indexOf("before = 1") < persisted.indexOf("func twice"));
        assertTrue(persisted.indexOf("func twice") < persisted.indexOf("after = twice"));
    }

    @Test
    void includeRejectsPackageDatabaseFiles() {
        TestPersistence persistence = new TestPersistence();
        UUID ownerId = UUID.randomUUID();
        VfsNode root = directory(ownerId, Optional.empty(), "/");
        StoredObject database = StoredObject.create(new com.follarce.domain.vfs.BinaryContent(
                "SQLite format 3".getBytes(StandardCharsets.UTF_8)),
                "application/vnd.sqlite3", NOW);
        persistence.vfs.saveObject(database);
        persistence.vfs.insertNode(root);
        persistence.vfs.insertNode(new VfsNode(UUID.randomUUID(), Optional.of(root.nodeId()),
                ownerId, "package.db", VfsNode.Type.FILE,
                Optional.of(database.objectHash()), Set.of(), false, NOW, NOW));

        assertThrows(com.follarce.fcl.FclRuntimeException.class,
                () -> new ProgramService(persistence).create(ownerId,
                        "include \"/package.db\"\n", "/"));
    }

    private static VfsNode directory(UUID ownerId, Optional<UUID> parent, String name) {
        return new VfsNode(UUID.randomUUID(), parent, ownerId, name,
                VfsNode.Type.DIRECTORY, Optional.empty(), Set.of(), false, NOW, NOW);
    }

    static final class TestPersistence implements TransactionExecutor, UserTransactionExecutor,
            TransactionContext {
        final MemoryProgramRepository programs = new MemoryProgramRepository();
        final MemoryVfsRepository vfs = new MemoryVfsRepository();
        final MemoryProcessRepository processes = new MemoryProcessRepository();
        final MemorySchedulerRepository scheduler = new MemorySchedulerRepository(processes);
        final MemoryTerminalRepository terminal = new MemoryTerminalRepository();
        final MemoryTimerRepository timers = new MemoryTimerRepository();
        final MemoryIpcRepository ipc = new MemoryIpcRepository();
        final MemoryPackageRepository packages = new MemoryPackageRepository();
        final MemoryEffectRepository effects = new MemoryEffectRepository();
        final MemoryAuthRepository auth = new MemoryAuthRepository();
        final MemoryEnvironmentRepository environment = new MemoryEnvironmentRepository();
        final MemoryAuditRepository audit = new MemoryAuditRepository();
        int runtimeTransactions;
        int userTransactions;
        UUID lastUser;
        Isolation lastIsolation;

        @Override
        public <T> T inTransaction(Isolation isolation, TransactionWork<T> work) {
            runtimeTransactions++;
            lastIsolation = isolation;
            return work.execute(this);
        }

        @Override
        public <T> T inUserTransaction(UUID userId, Isolation isolation,
                                       TransactionWork<T> work) {
            userTransactions++;
            lastUser = userId;
            lastIsolation = isolation;
            return work.execute(this);
        }

        @Override public ProgramRepository programs() { return programs; }
        @Override public ProcessRepository processes() { return processes; }
        @Override public SchedulerRepository scheduler() { return scheduler; }
        @Override public VfsRepository vfs() { return vfs; }
        @Override public IpcRepository ipc() { return ipc; }
        @Override public TimerRepository timers() { return timers; }
        @Override public PackageRepository packages() { return packages; }
        @Override public EffectRepository effects() { return effects; }
        @Override public AuthRepository auth() { return auth; }
        @Override public AuditRepository audit() { return audit; }
        @Override public TerminalRepository terminal() { return terminal; }
        @Override public EnvironmentRepository environment() { return environment; }
        @Override public void commit() { }
        @Override public void rollback() { }
        @Override public void close() { }
    }

    static final class MemoryTimerRepository implements TimerRepository {
        int processDeletes;
        UUID deletedProcess;

        @Override public void save(ProcessTimer timer) { }
        @Override public Optional<ProcessTimer> findById(UUID timerId) { return Optional.empty(); }
        @Override public List<ProcessTimer> claimDue(UUID runnerId, Instant now, int limit) {
            return List.of();
        }
        @Override public boolean update(ProcessTimer timer, ProcessTimer.Status expectedStatus) {
            return false;
        }
        @Override public int cancelForProcess(UUID processUid) {
            processDeletes++;
            deletedProcess = processUid;
            return 0;
        }
    }

    static final class MemoryEffectRepository implements EffectRepository {
        final Map<UUID, EffectRequest> requests = new LinkedHashMap<>();

        @Override public void registerWorker(UUID workerId, UUID bootId, Instant now) { }
        @Override public void save(EffectRequest effect) { requests.put(effect.effectId(), effect); }
        @Override public Optional<EffectRequest> findById(UUID effectId) {
            return Optional.ofNullable(requests.get(effectId));
        }
        @Override public List<EffectRequest> claimPending(UUID workerId, Instant now, int limit) {
            return List.of();
        }
        @Override public boolean update(EffectRequest effect, EffectRequest.Status expectedStatus) {
            requests.put(effect.effectId(), effect);
            return true;
        }
        @Override public int nextAttemptNumber(UUID effectId) { return 1; }
        @Override public void saveAttempt(EffectAttempt attempt) { }
        @Override public Optional<EffectAttempt> findAttempt(UUID attemptId) {
            return Optional.empty();
        }
        @Override public List<EffectAttempt> findAttempts(UUID effectId) { return List.of(); }
        @Override public boolean updateAttempt(EffectAttempt attempt,
                                               EffectAttempt.Status expectedStatus) {
            return true;
        }
    }

    static final class MemoryProgramRepository implements ProgramRepository {
        final Map<UUID, Program> byId = new LinkedHashMap<>();
        final Map<ObjectHash, Program> byHash = new LinkedHashMap<>();

        @Override
        public Optional<Program> findById(UUID programId) {
            return Optional.ofNullable(byId.get(programId));
        }

        @Override
        public Optional<Program> findByIdentity(ObjectHash programHash, String languageVersion,
                                                int runtimeFormatVersion) {
            return byId.values().stream().filter(program -> program.programHash().equals(programHash)
                    && program.languageVersion().equals(languageVersion)
                    && program.runtimeFormatVersion() == runtimeFormatVersion).findFirst();
        }

        @Override
        public Program saveIfAbsent(Program program) {
            Program existing = findByIdentity(program.programHash(), program.languageVersion(), program.runtimeFormatVersion()).orElse(null);
            if (existing != null) return existing;
            byId.put(program.programId(), program);
            byHash.put(program.programHash(), program);
            return program;
        }
    }

    static final class MemoryVfsRepository implements VfsRepository {
        final Map<ObjectHash, StoredObject> objects = new LinkedHashMap<>();
        final Map<UUID, VfsNode> nodes = new LinkedHashMap<>();
        final Map<UUID, FileLock> locks = new LinkedHashMap<>();
        long nextFencingToken = 1;

        @Override public void saveObject(StoredObject object) {
            objects.putIfAbsent(object.objectHash(), object);
        }
        @Override public Optional<StoredObject> findObject(ObjectHash hash) {
            return Optional.ofNullable(objects.get(hash));
        }
        @Override public Optional<VfsNode> findNode(UUID nodeId) {
            return Optional.ofNullable(nodes.get(nodeId));
        }
        @Override public Optional<VfsNode> findChild(UUID ownerId, Optional<UUID> parentNodeId,
                                                     String name) {
            return nodes.values().stream().filter(node -> node.ownerId().equals(ownerId))
                    .filter(node -> node.parentNodeId().equals(parentNodeId))
                    .filter(node -> node.name().equals(name)).findFirst();
        }
        @Override public void insertNode(VfsNode node) { nodes.put(node.nodeId(), node); }
        @Override public boolean replaceContent(UUID nodeId, Optional<ObjectHash> expected,
                                                ObjectHash replacement, Instant at) {
            throw new UnsupportedOperationException();
        }
        @Override public FileRevision appendRevision(UUID revisionId, UUID nodeId, UUID ownerId,
                ObjectHash objectHash, UUID createdBy, Instant createdAt) {
            throw new UnsupportedOperationException();
        }
        @Override public Optional<FileRevision> findRevision(UUID nodeId, long revisionNumber) {
            return Optional.empty();
        }
        @Override public List<FileRevision> findRevisions(UUID nodeId) { return List.of(); }
        @Override public void insertMount(VfsMount mount) {
            throw new UnsupportedOperationException();
        }
        @Override public Optional<VfsMount> findMount(UUID mountId) { return Optional.empty(); }
        @Override public List<VfsMount> findMounts(UUID ownerId) { return List.of(); }
        @Override public boolean disableMount(UUID mountId, UUID ownerId) { return false; }

        @Override
        public Optional<FileLock> acquireLock(UUID nodeId, UUID ownerId, UUID processUid,
                                              long executionEpoch, Instant leaseUntil, Instant at) {
            FileLock current = locks.get(nodeId);
            if (current != null && current.leaseUntil().isAfter(at)) return Optional.empty();
            FileLock lock = new FileLock(nextFencingToken++, leaseUntil);
            locks.put(nodeId, lock);
            return Optional.of(lock);
        }

        @Override
        public Optional<FileLock> renewLock(UUID nodeId, UUID ownerId, UUID processUid,
                                            long executionEpoch, long fencingToken,
                                            Instant leaseUntil, Instant at) {
            FileLock current = locks.get(nodeId);
            if (current == null || current.fencingToken() != fencingToken
                    || !current.leaseUntil().isAfter(at)) {
                return Optional.empty();
            }
            FileLock lock = new FileLock(fencingToken, leaseUntil);
            locks.put(nodeId, lock);
            return Optional.of(lock);
        }

        @Override
        public boolean releaseLock(UUID nodeId, UUID ownerId, UUID processUid,
                                   long executionEpoch, long fencingToken) {
            FileLock current = locks.get(nodeId);
            if (current == null || current.fencingToken() != fencingToken) return false;
            locks.remove(nodeId);
            return true;
        }

        @Override
        public boolean renameNode(UUID nodeId, UUID ownerId, String replacementName,
                                  Instant updatedAt) {
            VfsNode node = nodes.get(nodeId);
            if (node == null || !node.ownerId().equals(ownerId)
                    || node.parentNodeId().isEmpty()) {
                return false;
            }
            boolean taken = nodes.values().stream().anyMatch(other ->
                    !other.nodeId().equals(nodeId) && other.ownerId().equals(ownerId)
                            && other.parentNodeId().equals(node.parentNodeId())
                            && other.name().equals(replacementName));
            if (taken) return false;
            nodes.put(nodeId, new VfsNode(node.nodeId(), node.parentNodeId(), node.ownerId(),
                    replacementName, node.type(), node.currentObjectHash(),
                    node.capabilities(), node.revisionEnabled(), node.createdAt(), updatedAt));
            return true;
        }

        @Override
        public boolean deleteNode(UUID nodeId, UUID ownerId) {
            VfsNode node = nodes.get(nodeId);
            if (node == null || !node.ownerId().equals(ownerId)
                    || node.parentNodeId().isEmpty()) {
                return false;
            }
            boolean hasChildren = nodes.values().stream()
                    .anyMatch(other -> other.parentNodeId().filter(nodeId::equals).isPresent());
            if (hasChildren) return false;
            nodes.remove(nodeId);
            return true;
        }
    }

    static final class MemoryProcessRepository implements ProcessRepository {
        CilProcess current;
        final Map<UUID, CilProcess> inserted = new LinkedHashMap<>();
        UpdateResult forcedResult;
        int updates;
        long nextPid = 1;

        @Override public long allocatePid() { return nextPid++; }
        @Override public Optional<CilProcess> findByUid(UUID processUid) {
            if (current != null && current.identity().processUid().equals(processUid)) {
                return Optional.of(current);
            }
            return Optional.ofNullable(inserted.get(processUid));
        }
        @Override public Optional<CilProcess> findByPid(long pid) {
            if (current != null && current.identity().pid() == pid) return Optional.of(current);
            return inserted.values().stream()
                    .filter(process -> process.identity().pid() == pid).findFirst();
        }
        @Override public void insert(CilProcess process) {
            inserted.put(process.identity().processUid(), process);
            if (current == null) current = process;
        }
        @Override public UpdateResult update(CilProcess process, long expectedVersion,
                                             long expectedEpoch) {
            updates++;
            if (forcedResult != null) return forcedResult;
            CilProcess stored = findByUid(process.identity().processUid()).orElse(null);
            if (stored == null || stored.executionEpoch() != expectedEpoch) {
                return UpdateResult.EPOCH_FENCED;
            }
            if (stored.stateVersion() != expectedVersion) {
                return UpdateResult.VERSION_CONFLICT;
            }
            inserted.put(process.identity().processUid(), process);
            if (current != null && current.identity().processUid()
                    .equals(process.identity().processUid())) current = process;
            return UpdateResult.UPDATED;
        }
        @Override public UpdateResult updateClaimed(CilProcess process, long expectedVersion,
                                                    SchedulerClaim claim) {
            if (!process.identity().processUid().equals(claim.processUid())
                    || !process.ownerId().equals(claim.ownerId())) {
                return UpdateResult.EPOCH_FENCED;
            }
            return update(process, expectedVersion, claim.executionEpoch());
        }
    }

    static final class MemorySchedulerRepository implements SchedulerRepository {
        final MemoryProcessRepository processes;
        SchedulerClaim lease;
        boolean leaseValid = true;
        int heartbeats;
        int releases;
        int enqueues;

        MemorySchedulerRepository(MemoryProcessRepository processes) {
            this.processes = processes;
        }

        @Override public void enqueue(SchedulerQueueEntry entry) { enqueues++; }
        @Override public Optional<SchedulerClaim> claimNext(UUID runnerId, UUID bootId,
                Instant now, Duration leaseDuration) { return Optional.empty(); }
        @Override public boolean heartbeat(SchedulerClaim claim) {
            heartbeats++;
            return leaseValid && claim.equals(lease);
        }
        @Override public void release(UUID processUid, long executionEpoch) {
            releases++;
            if (lease != null && lease.processUid().equals(processUid)
                    && lease.executionEpoch() == executionEpoch) lease = null;
        }
        @Override public int releaseExpired(Instant now) { return 0; }
    }

    static final class MemoryIpcRepository implements IpcRepository {
        final Map<UUID, IpcMessage> messages = new LinkedHashMap<>();
        final Map<UUID, IpcDelivery> deliveries = new LinkedHashMap<>();
        int purgeResult;
        UUID purgeOwner;
        Instant purgeCutoff;
        Instant purgeNow;
        int purgeLimit;
        int receiverLocks;

        @Override public void saveChannel(IpcChannel channel) {
            throw new UnsupportedOperationException();
        }
        @Override public Optional<IpcChannel> findChannel(UUID channelId) {
            return Optional.empty();
        }
        @Override public void saveTopic(IpcTopic topic) {
            throw new UnsupportedOperationException();
        }
        @Override public Optional<IpcTopic> findTopic(String topicName) {
            return Optional.empty();
        }
        @Override public void saveSubscription(IpcSubscription subscription) {
            throw new UnsupportedOperationException();
        }
        @Override public Optional<UUID> selectChannelReceiver(UUID channelId) {
            return Optional.empty();
        }
        @Override public List<UUID> findTopicReceivers(UUID topicId) { return List.of(); }
        @Override public void saveMessage(IpcMessage message) {
            messages.put(message.messageId(), message);
        }
        @Override public void saveDeliveries(List<IpcDelivery> newDeliveries) {
            newDeliveries.forEach(delivery -> deliveries.put(delivery.deliveryId(), delivery));
        }
        @Override public Optional<IpcMessage> findMessage(UUID messageId) {
            return Optional.ofNullable(messages.get(messageId));
        }
        @Override public Optional<IpcDelivery> findDelivery(UUID deliveryId) {
            return Optional.ofNullable(deliveries.get(deliveryId));
        }
        @Override public List<IpcDelivery> findPending(UUID receiverProcessUid, int limit) {
            return deliveries.values().stream()
                    .filter(delivery -> delivery.receiverProcessUid().equals(receiverProcessUid))
                    .filter(delivery -> delivery.status() == IpcDelivery.Status.PENDING)
                    .limit(limit).toList();
        }
        @Override public void lockReceiverProcess(UUID receiverProcessUid) {
            receiverLocks++;
        }
        @Override public boolean updateDelivery(IpcDelivery delivery,
                                                 IpcDelivery.Status expectedStatus) {
            IpcDelivery current = deliveries.get(delivery.deliveryId());
            if (current == null || current.status() != expectedStatus) return false;
            deliveries.put(delivery.deliveryId(), delivery);
            return true;
        }
        @Override public int purgeMessages(UUID ownerId, Instant olderThan, Instant now,
                                           int limit) {
            purgeOwner = ownerId;
            purgeCutoff = olderThan;
            purgeNow = now;
            purgeLimit = limit;
            return purgeResult;
        }
    }

    static final class MemoryTerminalRepository implements TerminalRepository {
        boolean interrupt;
        final Map<UUID, TerminalSession> sessions = new LinkedHashMap<>();
        final Map<UUID, TerminalSession.Attachment> attachments = new LinkedHashMap<>();
        final List<TerminalSession.Input> inputs = new java.util.ArrayList<>();

        @Override public void saveSession(TerminalSession session) {
            sessions.put(session.sessionId(), session);
        }
        @Override public Optional<TerminalSession> findSession(UUID sessionId) {
            return Optional.ofNullable(sessions.get(sessionId));
        }
        @Override public void appendInput(TerminalSession.Input input) { inputs.add(input); }
        @Override public void saveAttachment(TerminalSession.Attachment attachment) {
            attachments.entrySet().removeIf(entry -> entry.getValue().sessionId()
                    .equals(attachment.sessionId()) && entry.getValue().detachedAt().isEmpty());
            attachments.put(attachment.processUid(), attachment);
        }
        @Override public Optional<TerminalSession.Attachment> findAttachment(
                UUID sessionId, UUID processUid) {
            return Optional.ofNullable(attachments.get(processUid))
                    .filter(value -> value.sessionId().equals(sessionId));
        }
        @Override public Optional<TerminalSession.Attachment> findActiveAttachment(UUID sessionId) {
            return attachments.values().stream()
                    .filter(value -> value.sessionId().equals(sessionId))
                    .filter(value -> value.detachedAt().isEmpty()).findFirst();
        }
        @Override public Optional<TerminalSession.Input> acceptPendingInput(
                UUID processUid, Instant at) {
            return Optional.empty();
        }
        @Override public void requestInterrupt(com.follarce.domain.process.ProcessInterrupt requested) {
            interrupt = requested.handledAt().isEmpty();
        }
        @Override public boolean consumeInterrupt(UUID processUid) {
            boolean consumed = interrupt;
            interrupt = false;
            return consumed;
        }
    }

    static final class MemoryPackageRepository implements PackageRepository {
        final Map<String, ProcessPackageBinding> processBindings = new LinkedHashMap<>();
        final Map<PackageRelease.Hash, PackageRelease> releases = new LinkedHashMap<>();
        final Map<UUID, List<com.follarce.domain.packageinfo.PackageInstallation.Member>> published =
                new LinkedHashMap<>();

        @Override public ReleaseWriteResult registerRelease(PackageIndex packageIndex) {
            throw new UnsupportedOperationException();
        }
        @Override public Optional<PackageRelease> findRelease(PackageRelease.Hash packageHash) {
            return Optional.ofNullable(releases.get(packageHash));
        }
        @Override public Optional<PackageRelease> findRelease(
                PackageRelease.Coordinate coordinate) {
            return Optional.empty();
        }
        @Override public List<PackageRelease> findReleases() {
            return List.copyOf(releases.values());
        }
        @Override public void saveProcessBinding(ProcessPackageBinding binding) {
            processBindings.put(binding.processUid() + ":" + binding.importName(), binding);
        }
        @Override public Optional<ProcessPackageBinding> findProcessBinding(
                UUID processUid, String importName) {
            return Optional.ofNullable(processBindings.get(processUid + ":" + importName));
        }
        @Override public List<ProcessPackageBinding> findProcessBindings(UUID processUid) {
            return processBindings.values().stream()
                    .filter(binding -> binding.processUid().equals(processUid))
                    .sorted(java.util.Comparator.comparing(ProcessPackageBinding::importName))
                    .toList();
        }
        @Override public void removeProcessBindings(UUID processUid) {
            processBindings.entrySet().removeIf(entry -> entry.getValue().processUid()
                    .equals(processUid));
        }
        @Override public boolean publishInstallation(UUID installationId, UUID ownerId,
                                                     ObjectHash rootFileHash, String source,
                                                     List<com.follarce.domain.packageinfo.PackageInstallation.Member> members,
                                                     Instant at) {
            published.put(installationId, members);
            return true;
        }
        @Override public Optional<PackageRelease> findInstalledReleaseByDatabaseFileHash(
                UUID ownerId, ObjectHash databaseFileHash) {
            return releases.values().stream()
                    .filter(release -> release.databaseFileHash().equals(databaseFileHash))
                    .findFirst();
        }
        @Override public List<PackageRelease> findInstalledReleases(UUID ownerId) {
            return List.copyOf(releases.values());
        }
    }

    static final class MemoryAuthRepository implements AuthRepository {
        final java.util.concurrent.atomic.AtomicReference<Set<Capability>> capabilities =
                new java.util.concurrent.atomic.AtomicReference<>(
                        Set.copyOf(java.util.EnumSet.allOf(Capability.class)));

        @Override public Optional<UserAccount> findUser(UUID userId) {
            return Optional.of(UserAccount.active(userId, "test", Instant.EPOCH));
        }
        @Override public Optional<UserAccount> findUser(String username) {
            return "test".equalsIgnoreCase(username)
                    ? Optional.of(UserAccount.active(new UUID(0, 1), "test", Instant.EPOCH))
                    : Optional.empty();
        }
        @Override public void saveUser(UserAccount user) { }
        @Override public String provisionPrincipal(UUID userId, char[] password) {
            return "cilexec_user_" + userId.toString().replace("-", "");
        }
        @Override public void disablePrincipal(UUID userId) { }
        @Override public Set<Capability> capabilities(UUID userId) {
            return capabilities.get();
        }
        @Override public void replaceCapabilities(UUID userId, Set<Capability> capabilities) { }
    }

    static final class MemoryEnvironmentRepository implements EnvironmentRepository {
        final Map<UUID, Map<String, String>> users = new LinkedHashMap<>();
        final Map<String, String> shared = new LinkedHashMap<>();
        SharedPolicy policy = new SharedPolicy(SharedPolicy.Mode.DENYLIST, Set.of());
        @Override public Optional<String> findUser(UUID ownerId, String name) {
            return Optional.ofNullable(users.getOrDefault(ownerId, Map.of()).get(name));
        }
        @Override public Map<String, String> findUsers(UUID ownerId) {
            return Map.copyOf(users.getOrDefault(ownerId, Map.of()));
        }
        @Override public void saveUser(UUID ownerId, String name, String value, Instant at) {
            users.computeIfAbsent(ownerId, ignored -> new LinkedHashMap<>()).put(name, value);
        }
        @Override public boolean deleteUser(UUID ownerId, String name) {
            Map<String, String> values = users.get(ownerId);
            return values != null && values.remove(name) != null;
        }
        @Override public Optional<String> findShared(String name) {
            return Optional.ofNullable(shared.get(name));
        }
        @Override public Map<String, String> findShared() { return Map.copyOf(shared); }
        @Override public void saveShared(String name, String value, UUID actorId, Instant at) {
            shared.put(name, value);
        }
        @Override public boolean deleteShared(String name) { return shared.remove(name) != null; }
        @Override public SharedPolicy sharedPolicy() { return policy; }
        @Override public void saveSharedPolicy(SharedPolicy policy, UUID actorId, Instant at) {
            this.policy = policy;
        }
    }

    static final class MemoryAuditRepository implements AuditRepository {
        final List<AuditEvent> events = new java.util.ArrayList<>();
        @Override public void append(AuditEvent event) { events.add(event); }
        @Override public List<AuditEvent> findByResource(
                String resourceType, String resourceId, int limit) {
            return events.stream().filter(event -> event.resourceType().equals(resourceType)
                    && event.resourceId().equals(resourceId)).limit(limit).toList();
        }
    }
}
