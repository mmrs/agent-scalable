import { effect, inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { recall, remember } from './api';

type Filters = Record<string, string | undefined>;

/** Opens a page with the filters it was last left with, where its address names none of them. */
export function lastFilters(page: string, keys: string[]): CanActivateFn {
  return (route) => {
    const asked = route.queryParams, kept = recall<Filters>('filters.' + page, {});
    const queryParams = Object.fromEntries(keys.filter((k) => kept[k]).map((k) => [k, kept[k]]));
    return keys.some((k) => asked[k]) || !Object.keys(queryParams).length ? true
      : inject(Router).createUrlTree(['/' + page], { queryParams: { ...asked, ...queryParams } });
  };
}

/** For a page's constructor: whatever filters it shows are the ones it opens with next time. */
export function keepFilters(page: string, shown: () => Filters): void { effect(() => remember('filters.' + page, shown())); }
