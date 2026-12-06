// Browser-only bridge. Coordinates come exclusively from observed native onScroll events.
function createScrollSettler(deliver, schedule = setTimeout, cancel = clearTimeout) {
 let timer, previous = {x: 0, y: 0}, disposed = false;
 return {
  observe(event) {
   const offset = event?.nativeEvent?.contentOffset;
   if (disposed || !Number.isFinite(offset?.x) || !Number.isFinite(offset?.y)) return;
   if (offset.x === previous.x && offset.y === previous.y) return;
   previous = {x: offset.x, y: offset.y};
   const observed = {nativeEvent: {...event.nativeEvent, contentOffset: {...previous}}};
   cancel(timer);
   timer = schedule(() => {timer = undefined; if (!disposed) deliver(observed);}, 120);
  },
  dispose() {disposed = true; cancel(timer);},
 };
}
module.exports = {createScrollSettler};
