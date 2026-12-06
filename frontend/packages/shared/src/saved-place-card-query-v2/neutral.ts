import {parseNeutralLibraryCategory,NEUTRAL_PLACE_HEADER} from "../place-resolution/neutral";
import {invalidMapPlace} from "../map-place-search/wire";
export function neutralLibraryQuery(query:Readonly<Record<string,unknown>>) {
 if(Object.hasOwn(query,"categoryGroupCode"))return invalidMapPlace();
 return {headers:NEUTRAL_PLACE_HEADER,libraryCategory:query.libraryCategory===undefined?undefined:parseNeutralLibraryCategory(query.libraryCategory)};
}
export {parseNeutralSavedPlaceCard,type NeutralSavedPlaceCard} from "../saved-place-card/neutral";
