import { redirect } from 'next/navigation';

/** Defects are tickets of type "defect" now. Old links and bookmarks land on the filtered board. */
export default function DefectsPage() {
  redirect('/tickets?type=defect');
}
