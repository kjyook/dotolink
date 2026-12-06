package com.pinpop.savedplacecourse.application.service;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.QueryKind;
import com.pinpop.savedplacecourse.application.port.in.CourseResult;
import com.pinpop.savedplacecourse.application.port.in.CourseResult.Reason;
import com.pinpop.savedplacecourse.application.port.in.SavedPlaceCourseUseCase;
import com.pinpop.savedplacecourse.application.port.out.CourseIdGenerator;
import com.pinpop.savedplacecourse.application.port.out.CourseStore;
import com.pinpop.savedplacecourse.application.port.out.CourseTransactions;
import com.pinpop.savedplacecourse.domain.CourseDigests;
import com.pinpop.savedplacecourse.domain.DayTimetable;
import com.pinpop.savedplacecourse.domain.CourseRecords;
import com.pinpop.savedplacecourse.domain.CourseRecords.Action;
import com.pinpop.savedplacecourse.domain.CourseRecords.Course;
import com.pinpop.savedplacecourse.domain.CourseRecords.Mutation;
import com.pinpop.savedplacecourse.domain.CourseRecords.Receipt;
import com.pinpop.savedplacecourse.domain.CourseRecords.Schedule;

/** Synchronous unit of work. Every failure after reservation throws through transaction rollback. */
public final class SavedPlaceCourseService implements SavedPlaceCourseUseCase {
    private static final long MAX = CourseCommands.MAX_INTEGER;
    private static final int PREVIEW_STOPS = 3;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final CourseStore store;
    private final CourseTransactions transactions;
    private final CoursePlaceProjectionUseCase projection;
    private final CourseIdGenerator ids;
    private final Clock clock;

    public SavedPlaceCourseService(CourseStore store, CourseTransactions transactions,
            CoursePlaceProjectionUseCase projection, CourseIdGenerator ids, Clock clock) {
        this.store = Objects.requireNonNull(store); this.transactions = Objects.requireNonNull(transactions);
        this.projection = Objects.requireNonNull(projection); this.ids = Objects.requireNonNull(ids);
        this.clock = Objects.requireNonNull(clock);
    }
    @Override public UUID dataEpoch(UUID owner){try{return projection.dataEpoch(owner);}catch(CoursePlaceProjectionUseCase.Failure rejected){throw new SavedPlaceCourseUseCase.PlaceAccessFailure(projectionReason(rejected));}}
    @Override public CourseResult mutate(CourseCommands.Mutation input) {
        Mutation command = new Mutation(input.ownerId(), Action.valueOf(input.action().name()),
                input.key(), input.targetId(), input.expectedRevision(), input.expectedLinkedScheduleCount(),
                input.name(), input.cardIds(), input.plannedForDate(), input.startTime(),input.dataEpoch(),input.placeContract());
        return neutral(terminal(() -> transactions.write(() -> mutateInside(command))),input.dataEpoch(),input.placeContract());
    }
    @Override public CourseResult mutateDay(CourseCommands.DayMutation input) {
        DayTimetable timetable;
        try {
            timetable = new DayTimetable(input.timetable().stops().stream()
                    .map(stop -> new DayTimetable.Stop(stop.cardId(),stop.arrivalTime(),
                            stop.stayMinutes(),stop.travelMinutesToNext())).toList());
        } catch (IllegalArgumentException | NullPointerException invalid) {
            return new CourseResult.Rejected(Reason.REQUEST_INVALID);
        }
        Mutation command = new Mutation(input.ownerId(), Action.valueOf(input.action().name()), input.key(),
                input.scheduleId(), input.expectedRevision(), null, input.name(), timetable.cardIds(),
                input.plannedForDate(), timetable.startTime(), input.dataEpoch(), input.placeContract(), timetable);
        return neutral(terminal(() -> transactions.write(() -> mutateInside(command))), input.dataEpoch(), input.placeContract());
    }
    private CourseResult mutateInside(Mutation command) {
        UUID owner = command.ownerId();
        require(command.dataEpoch()==null?store.ownerActive(owner,true):store.lockNeutralOwner(owner),Reason.OWNER_UNAVAILABLE);
        if(command.dataEpoch()!=null)require(command.dataEpoch().equals(projection.dataEpoch(owner)),Reason.PLACE_DATA_EPOCH_EXPIRED);
        byte[] key = CourseDigests.key(command.key()), digest = CourseDigests.request(command);
        var previous = store.committed(owner, key);
        if (previous.isPresent()) return replayAuthorized(previous.get(),command,digest);
        if(command.dataEpoch()!=null)require("neutral-v2".equals(command.placeContract()),Reason.PLACE_CONTRACT_REQUIRED);
        authorizeCommand(command);
        UUID request = id();
        Instant now = now();
        UUID retained=command.dataEpoch()==null?null:projection.retainRights(new CoursePlaceProjectionUseCase.Request(owner,commandMembers(command),false,command.dataEpoch(),command.placeContract()),now);
        if (!store.reserve(request, command, key, digest, now,retained)) {
            return replayAuthorized(store.committed(owner, key).orElseThrow(() -> abort(Reason.INTERNAL_ERROR)),command,digest);
        }
        Receipt receipt = switch (command.action()) {
            case CREATE_COURSE -> createCourse(command, now);
            case UPDATE_COURSE -> updateCourse(command, now);
            case DELETE_COURSE -> deleteCourse(command);
            case CREATE_SCHEDULE -> createSchedule(command, now);
            case UPDATE_SCHEDULE, DELETE_SCHEDULE -> changeSchedule(command, now);
            case CREATE_DAY_ITINERARY, UPDATE_DAY_ITINERARY -> saveDay(command, now);
        };
        store.record(request, owner, receipt, now);
        return receipt(receipt);
    }
    private CourseResult replayAuthorized(CourseRecords.CommittedRequest previous,Mutation command,byte[] digest){
        if(previous.dataEpoch()!=null){require(command.dataEpoch()!=null,Reason.PLACE_CONTRACT_REQUIRED);require(previous.dataEpoch().equals(command.dataEpoch()),Reason.PLACE_DATA_EPOCH_EXPIRED);if(previous.profile()==CourseRecords.ReceiptProfile.NAVER_V1)projection.requireRetainedRights(command.ownerId(),command.dataEpoch(),previous.rightsId());}
        return replay(previous,digest);
    }
    private CourseResult replay(CourseRecords.CommittedRequest previous, byte[] digest) {
        require(MessageDigest.isEqual(previous.digest(), digest), Reason.IDEMPOTENCY_CONFLICT);
        return receipt(Objects.requireNonNull(previous.receipt()));
    }
    private Receipt createCourse(Mutation command, Instant now) {
        var cards = cards(command.ownerId(), command.cards(), true,command.dataEpoch(),command.placeContract());
        requireMembers(cards, command.cards(), List.of());
        UUID course = id();
        store.createCourse(command.ownerId(), course, command.name(), command.cards(), now);
        return new Receipt(command.action(), course, null, 1L, null);
    }
    private Receipt updateCourse(Mutation command, Instant now) {
        Course course = lockedCourse(command.ownerId(), command.targetId());
        require(!course.dayItinerary(), Reason.DAY_ITINERARY_CONFLICT);
        revision(course.revision(), command.expectedRevision());
        long next = increment(course.revision());
        List<UUID> union = new ArrayList<>(new LinkedHashSet<>(course.cards()));
        for (UUID card : command.cards()) if (!union.contains(card)) union.add(card);
        var cards = cards(command.ownerId(), union, true,command.dataEpoch(),command.placeContract());
        requireMembers(cards, command.cards(), course.cards());
        store.updateCourse(command.ownerId(), course.id(), command.name(), command.cards(), next,
                later(now, course.updatedAt()));
        return new Receipt(command.action(), course.id(), null, next, null);
    }
    private Receipt deleteCourse(Mutation command) {
        Course course = lockedCourse(command.ownerId(), command.targetId());
        require(!course.dayItinerary(), Reason.DAY_ITINERARY_CONFLICT);
        revision(course.revision(), command.expectedRevision());
        require(course.linkedCount() == command.expectedCount(), Reason.LINKED_COUNT_CONFLICT);
        store.deleteCourse(command.ownerId(), course.id());
        return new Receipt(command.action(), course.id(), null, null, course.linkedCount());
    }
    private Receipt createSchedule(Mutation command, Instant now) {
        Course course = lockedCourse(command.ownerId(), command.targetId());
        require(!course.dayItinerary(), Reason.DAY_ITINERARY_CONFLICT);
        revision(course.revision(), command.expectedRevision());
        require(course.linkedCount() < MAX, Reason.LIMIT_EXHAUSTED);
        var cards = cards(command.ownerId(), course.cards(), true,command.dataEpoch(),command.placeContract());
        requireMembers(cards, course.cards(), List.of());
        date(command, now);
        UUID schedule = id();
        store.createSchedule(command.ownerId(), schedule, course.id(), command.date(), command.time(), now);
        return new Receipt(command.action(), course.id(), schedule, 1L, null);
    }
    private Receipt changeSchedule(Mutation command, Instant now) {
        UUID parent = store.scheduleParent(command.ownerId(), command.targetId())
                .orElseThrow(() -> abort(Reason.NOT_FOUND));
        Course course = lockedCourse(command.ownerId(), parent);
        Schedule schedule = store.schedule(command.ownerId(), command.targetId(), true)
                .orElseThrow(() -> abort(Reason.NOT_FOUND));
        require(schedule.courseId().equals(course.id()), Reason.INTERNAL_ERROR);
        revision(schedule.revision(), command.expectedRevision());
        if (command.action() == Action.DELETE_SCHEDULE) {
            store.deleteSchedule(command.ownerId(), schedule.id());
            if (course.dayItinerary()) store.deleteCourse(command.ownerId(), course.id());
            return new Receipt(command.action(), course.id(), schedule.id(), null, null);
        }
        require(!course.dayItinerary(), Reason.DAY_ITINERARY_CONFLICT);
        long next = increment(schedule.revision());
        date(command, now);
        store.updateSchedule(command.ownerId(), schedule.id(), command.date(), command.time(), next,
                later(now, schedule.updatedAt()));
        return new Receipt(command.action(), course.id(), schedule.id(), next, null);
    }
    private Receipt saveDay(Mutation command, Instant now) {
        require(!command.date().isBefore(now.atZone(SEOUL).toLocalDate()), Reason.REQUEST_INVALID);
        if (command.action() == Action.CREATE_DAY_ITINERARY) {
            var projected = cards(command.ownerId(),command.cards(),true,command.dataEpoch(),command.placeContract());
            requireMembers(projected,command.cards(),List.of());
            UUID course = id(), schedule = id();
            store.createCourse(command.ownerId(),course,command.name(),command.cards(),now);
            store.markDayCourse(command.ownerId(),course);
            store.createSchedule(command.ownerId(),schedule,course,command.date(),command.time(),now);
            store.saveTimetable(command.ownerId(),schedule,command.timetable());
            return new Receipt(command.action(),course,schedule,1L,null);
        }
        UUID parent = store.scheduleParent(command.ownerId(),command.targetId()).orElseThrow(() -> abort(Reason.NOT_FOUND));
        Course course = lockedCourse(command.ownerId(),parent);
        Schedule schedule = store.schedule(command.ownerId(),command.targetId(),true).orElseThrow(() -> abort(Reason.NOT_FOUND));
        require(course.dayItinerary() && schedule.timetable() != null,Reason.DAY_ITINERARY_CONFLICT);
        revision(schedule.revision(),command.expectedRevision());
        var union = new LinkedHashSet<>(course.cards()); union.addAll(command.cards());
        var projected = cards(command.ownerId(),List.copyOf(union),true,command.dataEpoch(),command.placeContract());
        requireMembers(projected,command.cards(),course.cards());
        long next = increment(schedule.revision());
        store.updateCourse(command.ownerId(),course.id(),command.name(),command.cards(),increment(course.revision()),later(now,course.updatedAt()));
        store.updateSchedule(command.ownerId(),schedule.id(),command.date(),command.time(),next,later(now,schedule.updatedAt()));
        store.saveTimetable(command.ownerId(),schedule.id(),command.timetable());
        return new Receipt(command.action(),course.id(),schedule.id(),next,null);
    }
    private void date(Mutation command, Instant now) {
        require(!command.date().isBefore(now.atZone(SEOUL).toLocalDate()), Reason.SCHEDULE_DATE_INVALID);
    }
    private Course lockedCourse(UUID owner, UUID id) {
        return store.course(owner, id, true).orElseThrow(() -> abort(Reason.NOT_FOUND));
    }
    private static void requireMembers(Map<UUID, CoursePlaceProjectionUseCase.Card> cards,
            List<UUID> requested, List<UUID> current) {
        for (UUID id : requested) require(cards.containsKey(id), Reason.NOT_FOUND);
        for (UUID id : requested) require(cards.get(id).active() || current.contains(id), Reason.REMOVED_PLACE_CONFLICT);
    }
    @Override public CourseResult query(CourseCommands.Query query) {
        var result = terminal(() -> transactions.read(() -> queryInside(query)));
        if (query.tiktok() && !(result instanceof CourseResult.Rejected))
            return new CourseResult.Neutral(query.dataEpoch(), result, query.placeContract(), query.sourceContract());
        return neutral(result,query.dataEpoch(),query.placeContract());
    }
    private CourseResult queryInside(CourseCommands.Query query) {
        UUID owner = query.ownerId();
        require(store.ownerActive(owner, false), Reason.OWNER_UNAVAILABLE);
        if(query.dataEpoch()!=null)require(query.dataEpoch().equals(projection.dataEpoch(owner)),Reason.PLACE_DATA_EPOCH_EXPIRED);
        return switch (query.kind()) {
            case COURSE -> {
                Course value = store.course(owner, query.resourceId(), false).orElseThrow(() -> abort(Reason.NOT_FOUND));
                yield new CourseResult.CourseFound(hydrate(owner, List.of(value),query.dataEpoch(),query.placeContract(),query.tiktok()).get(value.id()));
            }
            case SCHEDULE, DAY_SCHEDULE -> {
                Schedule value = store.schedule(owner, query.resourceId(), false).orElseThrow(() -> abort(Reason.NOT_FOUND));
                var course = store.coursesByIds(owner, List.of(value.courseId()));
                var detail = schedule(value, hydrate(owner, course,query.dataEpoch(),query.placeContract(),query.tiktok()));
                yield query.kind() == QueryKind.DAY_SCHEDULE
                        ? new CourseResult.DayScheduleFound(course.getFirst().dayItinerary() ? "DAY_ITINERARY" : "REUSABLE",detail,timetable(value.timetable()))
                        : new CourseResult.ScheduleFound(detail);
            }
            case COURSES -> coursePage(query);
            case SCHEDULES -> schedulePage(query);
            case CALENDAR -> {
                var members=store.calendarCardIds(owner,query.date());
                for(int from=0;from<members.size();from+=500)
                    cards(owner,members.subList(from,Math.min(from+500,members.size())),false,query.dataEpoch(),query.placeContract());
                var counts = store.calendar(owner, query.date()).stream().collect(java.util.stream.Collectors.toMap(
                        CourseRecords.Day::date, CourseRecords.Day::count));
                List<CourseResult.Day> days = new ArrayList<>();
                for (int offset = 0; offset < 7; offset++) {
                    var day = query.date().plusDays(offset);
                    long count = counts.getOrDefault(day, 0L);
                    require(count >= 0 && count <= MAX, Reason.INTERNAL_ERROR);
                    days.add(new CourseResult.Day(day, count));
                }
                yield new CourseResult.Calendar(query.date(), days);
            }
        };
    }
    private CourseResult coursePage(CourseCommands.Query query) {
        List<Course> candidates = store.courses(query.ownerId(), query.limit() + 1, anchor(query.anchor()));
        List<Course> page = candidates.stream().limit(query.limit()).toList();
        List<Course> rows = store.coursesByIds(query.ownerId(), page.stream().map(Course::id).toList());
        Map<UUID, CourseResult.Course> hydrated = hydrate(query.ownerId(), rows,query.dataEpoch(),query.placeContract(),query.tiktok());
        List<CourseResult.CourseRow> items = new ArrayList<>();
        for (Course row : page) {
            CourseResult.Course course = hydrated.get(row.id());
            require(course != null, Reason.INTERNAL_ERROR);
            var activePlaces = course.stops().stream().map(CourseResult.Stop::place).filter(Objects::nonNull).toList();
            var representative = activePlaces.stream().filter(place -> place.thumbnail() != null).findFirst().orElse(null);
            var source = representative == null
                    ? activePlaces.stream().map(CourseResult.Place::primarySource).filter(Objects::nonNull).findFirst().orElse(null)
                    : representative.primarySource();
            items.add(new CourseResult.CourseRow(course.courseId(), course.name(), course.revision(), course.stops().size(),
                    !course.canSchedule(), course.linkedScheduleCount(),
                    representative == null ? null : representative.thumbnail(), course.updatedAt(), source,
                    query.listPreview() ? previewStops(course) : null));
        }
        CourseCommands.Anchor next = candidates.size() <= query.limit() ? null : new CourseCommands.Anchor(
                page.getLast().id(), page.getLast().updatedAt(), null);
        return new CourseResult.Courses(items, query.limit(), next, query.listPreview());
    }
    /** Leading ACTIVE stops in visit order regardless of photo, unlike the representative thumbnail rule. */
    private static List<CourseResult.PreviewStop> previewStops(CourseResult.Course course) {
        return course.stops().stream().filter(stop -> stop.place() != null).limit(PREVIEW_STOPS)
                .map(stop -> new CourseResult.PreviewStop(stop.ordinal(), stop.cardId(), stop.place().thumbnail())).toList();
    }
    private CourseResult schedulePage(CourseCommands.Query query) {
        List<Schedule> candidates = store.schedules(query.ownerId(), query.date(), query.limit() + 1, anchor(query.anchor()));
        List<Schedule> page = candidates.stream().limit(query.limit()).toList();
        var courses = store.coursesByIds(query.ownerId(), page.stream().map(Schedule::courseId).distinct().toList());
        var hydrated = hydrate(query.ownerId(), courses,query.dataEpoch(),query.placeContract(),query.tiktok());
        List<CourseResult.Schedule> items = page.stream().map(row -> schedule(row, hydrated)).toList();
        CourseCommands.Anchor next = candidates.size() <= query.limit() ? null : new CourseCommands.Anchor(
                page.getLast().id(), null, page.getLast().time());
        if (!query.listPreview()) return new CourseResult.Schedules(query.date(), items, query.limit(), next);
        Map<UUID, Course> parents = new HashMap<>();
        for (Course course : courses) parents.put(course.id(), course);
        List<CourseResult.ScheduleKind> kinds = new ArrayList<>();
        for (Schedule row : page) {
            Course parent = parents.get(row.courseId());
            require(parent != null && parent.dayItinerary() == (row.timetable() != null), Reason.INTERNAL_ERROR);
            kinds.add(new CourseResult.ScheduleKind(parent.dayItinerary() ? "DAY_ITINERARY" : "REUSABLE", timetable(row.timetable())));
        }
        return new CourseResult.Schedules(query.date(), items, query.limit(), next, kinds);
    }
    private Map<UUID, CourseResult.Course> hydrate(UUID owner, List<Course> courses,UUID epoch,String contract,boolean tiktok) {
        require(courses.size() <= 50, Reason.INTERNAL_ERROR);
        List<UUID> wanted = courses.stream().flatMap(course -> course.cards().stream()).distinct().toList();
        Map<UUID, CoursePlaceProjectionUseCase.Card> projected = cards(owner, wanted, false,epoch,contract,tiktok);
        Map<UUID, CourseResult.Course> result = new HashMap<>();
        for (Course course : courses) {
            require(!course.cards().isEmpty() && course.cards().size() <= 10
                    && course.cards().stream().distinct().count() == course.cards().size()
                    && course.revision() >= 1 && course.revision() <= MAX
                    && course.linkedCount() >= 0 && course.linkedCount() <= MAX, Reason.INTERNAL_ERROR);
            require(CourseCommands.normalizeName(course.name()).equals(course.name()), Reason.INTERNAL_ERROR);
            List<CourseResult.Stop> stops = new ArrayList<>();
            for (UUID id : course.cards()) {
                var card = projected.get(id);
                require(card != null, Reason.INTERNAL_ERROR);
                CourseResult.Place place = card.active() ? new CourseResult.Place(card.displayName(),
                        new CourseResult.Address(card.addressKind(), card.displayAddress(), card.road(), card.lot()),
                        new CourseResult.Category(card.categoryGroupName() != null ? card.categoryGroupName() : card.categoryName(),
                                card.categoryName(), card.categoryGroupCode(), card.categoryGroupName()),
                        card.thumbnailUrl() == null ? null : new CourseResult.Thumbnail(card.thumbnailUrl()),
                        null, card.source() == null ? null : new CourseResult.Source(card.source().platform(), card.source().url())) : null;
                if(place!=null&&card.neutral()!=null)place=new CourseResult.Place(place.displayName(),place.address(),place.category(),place.thumbnail(),narrow(card.neutral(),place.thumbnail()),place.primarySource());
                stops.add(new CourseResult.Stop(stops.size(), id, card.active() ? "ACTIVE" : "REMOVED", place));
            }
            result.put(course.id(), new CourseResult.Course(course.id(), course.name(), course.revision(), stops,
                    course.linkedCount(), stops.stream().allMatch(stop -> stop.place() != null),
                    course.createdAt(), course.updatedAt()));
        }
        return result;
    }
    private Map<UUID, CoursePlaceProjectionUseCase.Card> cards(UUID owner, List<UUID> ids, boolean lock,UUID epoch,String contract) {
        return cards(owner,ids,lock,epoch,contract,false);
    }
    private Map<UUID, CoursePlaceProjectionUseCase.Card> cards(UUID owner,List<UUID> ids,boolean lock,UUID epoch,String contract,boolean tiktok) {
        // UUID.compareTo uses signed longs; canonical string order matches PostgreSQL's unsigned UUID order.
        List<UUID> sorted = ids.stream().distinct().sorted(java.util.Comparator.comparing(UUID::toString)).toList();
        var rows = projection.project(new CoursePlaceProjectionUseCase.Request(owner, sorted, lock,epoch,contract,tiktok));
        Map<UUID, CoursePlaceProjectionUseCase.Card> result = new HashMap<>();
        for (var row : rows) require(sorted.contains(row.cardId()) && result.put(row.cardId(), row) == null, Reason.INTERNAL_ERROR);
        return result;
    }
    private void authorizeCommand(Mutation command){var wanted=commandMembers(command);if(!wanted.isEmpty())cards(command.ownerId(),wanted,false,command.dataEpoch(),command.placeContract());}
    private List<UUID> commandMembers(Mutation command){
        var wanted=new LinkedHashSet<UUID>(command.cards());UUID course=command.targetId();
        if(course!=null&&(command.action()==Action.UPDATE_SCHEDULE||command.action()==Action.DELETE_SCHEDULE||command.action()==Action.UPDATE_DAY_ITINERARY))course=store.scheduleParent(command.ownerId(),course).orElse(null);
        if(course!=null)store.course(command.ownerId(),course,false).ifPresent(value->wanted.addAll(value.cards()));
        return List.copyOf(wanted);
    }
    private static CourseResult neutral(CourseResult result,UUID epoch,String contract){return epoch==null||result instanceof CourseResult.Rejected?result:new CourseResult.Neutral(epoch,result,contract);}
    private static Reason projectionReason(CoursePlaceProjectionUseCase.Failure failure){return switch(failure.kind()){
        case TEMPORARILY_UNAVAILABLE->Reason.TEMPORARILY_UNAVAILABLE;case INTERNAL->Reason.INTERNAL_ERROR;
        case PLACE_CONTRACT_REQUIRED->Reason.PLACE_CONTRACT_REQUIRED;case PLACE_DATA_EPOCH_EXPIRED->Reason.PLACE_DATA_EPOCH_EXPIRED;case PLACE_CAPABILITY_UNAVAILABLE->Reason.PLACE_CAPABILITY_UNAVAILABLE;
    };}
    private static CourseResult.NeutralPlace narrow(CoursePlaceProjectionUseCase.Neutral v,CourseResult.Thumbnail thumbnail){return new CourseResult.NeutralPlace(v.cardId(),v.placeId(),v.dataEpoch(),v.origin(),v.identityStatus(),v.rewardGroupId(),v.visitAvailability(),v.name(),v.roadAddress(),v.lotAddress(),v.providerCategoryRaw(),new CourseResult.ProviderCategory(v.category().name(),null,null),v.libraryCategory(),v.displayCategoryLabel(),v.categoryPolicyVersion(),v.location()==null?null:new CourseResult.Location(v.location().longitude(),v.location().latitude()),v.coordinateKind(),new CourseResult.MapAction(v.mapAction().provider(),v.mapAction().mode(),v.mapAction().url(),v.mapAction().provenance()),v.revision(),thumbnail,v.identityScheme());}
    private static CourseCommands.Timetable timetable(DayTimetable value) {
        return value == null ? null : new CourseCommands.Timetable(value.stops().stream().map(stop ->
                new CourseCommands.TimedStop(stop.cardId(),stop.arrivalTime(),stop.stayMinutes(),stop.travelMinutesToNext())).toList());
    }
    private static CourseResult.Schedule schedule(Schedule row, Map<UUID, CourseResult.Course> courses) {
        var course = courses.get(row.courseId());
        require(course != null, Reason.INTERNAL_ERROR);
        return new CourseResult.Schedule(row.id(), row.revision(), row.date(), row.time(), course, row.createdAt(), row.updatedAt());
    }
    private static CourseRecords.Anchor anchor(CourseCommands.Anchor anchor) {
        return anchor == null ? null : new CourseRecords.Anchor(anchor.id(), anchor.updatedAt(), anchor.startTime());
    }
    private static CourseResult.Receipt receipt(Receipt value) {
        return new CourseResult.Receipt(CourseCommands.Action.valueOf(value.action().name()),
                value.courseId(), value.scheduleId(), value.revision(), value.deletedCount());
    }
    private CourseResult terminal(java.util.function.Supplier<CourseResult> operation) {
        try { return Objects.requireNonNull(operation.get()); }
        catch (Abort failure) { return new CourseResult.Rejected(failure.reason); }
        catch (CourseTransactions.Failure failure) {
            return new CourseResult.Rejected(failure.kind() == CourseTransactions.Failure.Kind.TEMPORARILY_UNAVAILABLE
                    ? Reason.TEMPORARILY_UNAVAILABLE : Reason.INTERNAL_ERROR);
        }
        catch (CoursePlaceProjectionUseCase.Failure failure) {
            return new CourseResult.Rejected(projectionReason(failure));
        }
        catch (RuntimeException failure) { return new CourseResult.Rejected(Reason.INTERNAL_ERROR); }
    }
    private UUID id() {
        UUID value = ids.newId();
        require(value != null && value.version() == 4 && value.variant() == 2, Reason.INTERNAL_ERROR);
        return value;
    }
    private Instant now() {
        Instant value = clock.instant().truncatedTo(ChronoUnit.MICROS);
        require(!value.isBefore(Instant.parse("0001-01-01T00:00:00Z"))
                && !value.isAfter(Instant.parse("9999-12-31T23:59:59.999999Z")), Reason.INTERNAL_ERROR);
        return value;
    }
    private static Instant later(Instant now, Instant previous) { return now.isBefore(previous) ? previous : now; }
    private static void revision(long actual, long expected) { require(actual == expected, Reason.REVISION_CONFLICT); }
    private static long increment(long value) { require(value < MAX, Reason.LIMIT_EXHAUSTED); return value + 1; }
    private static void require(boolean valid, Reason reason) { if (!valid) throw abort(reason); }
    private static Abort abort(Reason reason) { return new Abort(reason); }
    private static final class Abort extends RuntimeException {
        private final Reason reason;
        private Abort(Reason reason) { super("course operation rejected"); this.reason = reason; }
    }
}
